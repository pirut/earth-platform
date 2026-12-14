# SPDX-License-Identifier: LGPL-3.0-only
"""LGPL-3.0-only. Explicit network enrollment of one native 1 m research window."""
import argparse
import json
from pathlib import Path
import time
import xml.etree.ElementTree as ET
import urllib.request
import numpy as np
import rasterio as rio
from rasterio.windows import Window
from ranges import Ranges, digest
from snapshot import ID, canonical, validate_array

PROJECT = 'WA_PierceCounty_2020_A20'
BASE = 'https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/1m/Projects/' + PROJECT + '/'
NAME = 'USGS_1M_10_x56y522_' + PROJECT
URL = BASE + 'TIFF/' + NAME + '.tif'
META = BASE + 'metadata/' + NAME + '.xml'
ENV = dict(GDAL_DISABLE_READDIR_ON_OPEN='EMPTY_DIR', GDAL_HTTP_TIMEOUT='25',
           GDAL_HTTP_MAX_RETRY='0', GDAL_HTTP_MULTIRANGE='SERIAL', GDAL_CACHEMAX=16,
           CPL_VSIL_CURL_ALLOWED_EXTENSIONS='.tif', VSI_CACHE=False)


def read_window(source, window):
    if any(value != int(value) for value in (window.width, window.height, window.row_off, window.col_off)) or not (2 <= window.width <= 2048 and 2 <= window.height <= 2048):
        raise ValueError('A native integer window of at most 2048 squared cells is required')
    start = time.perf_counter()
    with source.bridge() as bridge, rio.Env(**ENV):
        try:
            with rio.open(bridge) as ds:
                if ds.crs.to_epsg() != 26910 or ds.res != (1.0, 1.0) or ds.count != 1:
                    raise ValueError('Not the expected native NAD83 UTM 10N 1 m DEM')
                if window.col_off < 0 or window.row_off < 0 or window.col_off + window.width > ds.width or window.row_off + window.height > ds.height:
                    raise ValueError('Window outside source')
                data = ds.read(1, window=window, masked=True)
                if np.ma.getmaskarray(data).any():
                    raise ValueError('Coverage hole: nodata in requested window')
                array = np.asarray(data, dtype='<f4')
                validate_array(array, int(window.width), int(window.height))
                transform = ds.window_transform(window)
                bounds = list(rio.transform.array_bounds(*array.shape, transform))
                full_bounds = list(ds.bounds)
        except Exception:
            if source.error:
                raise source.error
            raise
    return array, bounds, full_bounds, time.perf_counter() - start


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--enroll-offline-earth-pilot', action='store_true', required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--pins', type=Path, default=Path(__file__).with_name('piercecounty-range-pins.json'),
                        help='Reviewed content hashes; unknown ranges fail before transfer')
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(META, timeout=20) as response:
        metadata = response.read(131073)
    if len(metadata) > 131072:
        raise ValueError('Oversized metadata')
    root = ET.fromstring(metadata)
    # Project-specific evidence, rather than inferring a vertical datum from UTM.
    abstract = root.findtext('.//abstract', '')
    if ('All bare earth elevation values are in meters and are referenced to the North American Vertical Datum of 1988 (NAVD88).' not in abstract
        or 'All 3DEP products are public domain.' not in abstract
        or root.findtext('.//utmzone') != '10'):
        raise ValueError('Metadata does not establish expected datum, units, zone and license')
    existing = json.loads(args.pins.read_text())
    if existing['url'] != URL or existing['metadata_sha256'] != digest(metadata):
        raise ValueError('Metadata or source URL changed')
    source = Ranges(URL, pins=existing['ranges'])
    # Same location as wadem.py, 1000 x 1000 exact 1 m cells; no output resampling.
    array, bounds, full, seconds = read_window(source, Window(4500, 4500, 1000, 1000))
    array_sha = digest(array.tobytes())
    cache = args.output / (ID + '-' + array_sha[:16])
    cache.mkdir(exist_ok=True)
    manifest = dict(schema=1, id=ID, status='experimental-offline', project=PROJECT,
                    url=URL, metadata_url=META, metadata_sha256=digest(metadata),
                    array_sha256=array_sha, width=1000, height=1000,
                    bounds_utm=bounds, source_bounds_utm=full, resolution_metres=1,
                    horizontal_crs='EPSG:26910', vertical_datum='NAVD88', units='metres',
                    license='public-domain-USGS',
                    credits=['CREDITS.md', 'THIRD_PARTY_NOTICES.md',
                             'minecraft/src/main/templates/META-INF/neoforge.mods.toml'])
    (cache / 'height.f32').write_bytes(array.tobytes())
    raw = canonical(manifest)
    (cache / 'manifest.json').write_bytes(raw)
    (cache / 'source.xml').write_bytes(metadata)
    pins = dict(url=URL, metadata_sha256=digest(metadata), ranges={r['range']: r['sha256'] for r in source.requests})
    (args.output / 'range-pins.json').write_bytes(canonical(pins))
    stats = dict(cold_bytes=source.bytes, metadata_bytes=len(metadata), requests=source.requests,
                 object_bytes=source.size, seconds=seconds, manifest=str(cache / 'manifest.json'),
                 manifest_sha256=digest(raw), array_sha256=array_sha)
    (args.output / 'acquire.json').write_text(json.dumps(stats, indent=2) + '\n')
    print(json.dumps({k: v for k, v in stats.items() if k != 'requests'}, indent=2))


if __name__ == '__main__':
    main()
