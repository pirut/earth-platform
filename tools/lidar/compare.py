# SPDX-License-Identifier: LGPL-3.0-only
"""LGPL-3.0-only. Measure a native 1 m snapshot against Earth's pinned 10 m input.

These are source comparisons, not Minecraft renders or independent accuracy tests.
"""
import argparse
import json
import math
from pathlib import Path
import resource
import statistics
import time
import urllib.request
from unittest.mock import patch
import numpy as np
import rasterio as rio
from rasterio.windows import Window, from_bounds
from pyproj import Transformer
from PIL import Image, ImageDraw, ImageFont
from acquire import ENV
from ranges import Ranges, digest
from snapshot import Snapshot, canonical

BASELINE = 'https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/13/TIFF/historical/n48w123/USGS_13_n48w123_20240327.tif'


def bilinear(array, columns, rows):
    c = np.floor(columns).astype(int)
    r = np.floor(rows).astype(int)
    dx, dy = columns - c, rows - r
    if c.min() < 0 or r.min() < 0 or c.max() + 1 >= array.shape[1] or r.max() + 1 >= array.shape[0]:
        raise ValueError('Bilinear footprint extends outside acquired input')
    return (array[r, c] * (1-dx) * (1-dy) + array[r, c+1] * dx * (1-dy)
            + array[r+1, c] * (1-dx) * dy + array[r+1, c+1] * dx * dy)


def baseline(bounds, output):
    pins = json.loads(Path(__file__).with_name('baseline-range-pins.json').read_text())
    if pins['url'] != BASELINE:
        raise ValueError('Wrong baseline pin URL')
    source = Ranges(BASELINE, pins=pins['ranges'])
    west, south, east, north = bounds
    project = Transformer.from_crs(26910, 4269, always_xy=True)
    x, y = np.meshgrid(west + np.arange(1000) + .5, north - np.arange(1000) - .5)
    longitude, latitude = project.transform(x, y)
    start = time.perf_counter()
    with source.bridge() as bridge, rio.Env(**ENV):
        with rio.open(bridge) as ds:
            if ds.crs.to_epsg() != 4269 or ds.count != 1 or abs(ds.res[0] - 1/10800) > 1e-10:
                raise ValueError('Wrong baseline projection or resolution')
            rectangle = from_bounds(longitude.min(), latitude.min(), longitude.max(), latitude.max(), ds.transform)
            left, top = math.floor(rectangle.col_off)-2, math.floor(rectangle.row_off)-2
            width, height = math.ceil(rectangle.width)+5, math.ceil(rectangle.height)+5
            window = Window(left, top, width, height)
            values = ds.read(1, window=window, masked=True)
            if np.ma.getmaskarray(values).any() or not np.isfinite(values).all():
                raise ValueError('Baseline data missing; comparison must fail')
            transform = ds.window_transform(window)
            crs = ds.crs.to_string()
            native_shape = list(values.shape)
            column = (longitude - transform.c) / transform.a - .5
            row = (latitude - transform.f) / transform.e - .5
            result = bilinear(np.asarray(values), column, row).astype('<f4')
    elapsed = time.perf_counter() - start
    (output / 'baseline-native.f32').write_bytes(np.asarray(values, dtype='<f4').tobytes())
    (output / 'baseline-at-1m.f32').write_bytes(result.tobytes())
    info = dict(url=BASELINE, cold_bytes=source.bytes, seconds=elapsed,
                native_shape=native_shape, crs=crs, transform=list(transform),
                ranges=source.requests, array_sha256=digest(result.tobytes()),
                native_sha256=digest(np.asarray(values, dtype='<f4').tobytes()))
    (output / 'baseline.json').write_text(json.dumps(info, indent=2) + '\n')
    return result, info


def hillshade(array):
    dy, dx = np.gradient(array.astype(float))
    # Same 45 degree illumination, 315 degree azimuth, unit vertical exaggeration.
    light = np.array([-.5, -.5, 2**-.5])
    shade = (-dx*light[0] - dy*light[1] + light[2]) / np.sqrt(dx*dx+dy*dy+1)
    return (np.clip(shade, 0, 1)*255).astype(np.uint8)


def figure(before, after, metrics, path):
    image = Image.new('RGB', (1540, 1040), '#faf8f2')
    draw = ImageDraw.Draw(image)
    try:
        title = ImageFont.truetype('/System/Library/Fonts/Helvetica.ttc', 24)
        font = ImageFont.truetype('/System/Library/Fonts/Helvetica.ttc', 18)
    except OSError:
        title = font = ImageFont.load_default()
    draw.text((25, 18), 'OFFLINE SOURCE COMPARISON | Pierce County, Washington | 1 km x 1 km', fill='#17232a', font=title)
    draw.text((25, 56), 'Before: pinned USGS 1/3 arc-second (about 10 m)', fill='black', font=font)
    draw.text((790, 56), 'After: USGS 1 m, Pierce County 2020 project', fill='black', font=font)
    # Matched geographic footprint, lighting and scaling, not matched game screenshots.
    for array, xpos in [(before, 25), (after, 790)]:
        panel = Image.fromarray(hillshade(array)).convert('RGB').resize((725, 725), Image.Resampling.LANCZOS)
        image.paste(panel, (xpos, 92))
        draw.rectangle((xpos+20, 782, xpos+165, 788), fill='white')
        draw.text((xpos+20, 754), '200 m', fill='white', font=font)
    draw.text((25, 840), 'Bare-ground DEM hillshade; azimuth 315 deg, altitude 45 deg, no vertical exaggeration.', fill='black', font=font)
    draw.text((25, 869), 'Native 1 m data preserved in cache. Display downscaled to 725 px per panel.', fill='black', font=font)
    draw.text((25, 898), f"Difference vs 1 m: mean absolute {metrics['mae_metres']:.3f} m; p95 {metrics['p95_abs_metres']:.3f} m; RMSE {metrics['rmse_metres']:.3f} m.", fill='black', font=font)
    draw.text((25, 927), 'Differences include source editions and sampling; no independent ground-truth accuracy claim.', fill='black', font=font)
    draw.text((25, 956), 'Not a Minecraft render. UTM NAD83 zone 10N / NAVD88 metres. No runtime activation.', fill='black', font=font)
    draw.text((25, 991), 'Source: U.S. Geological Survey 3DEP (public domain); cropped, resampled baseline, computed hillshade.', fill='black', font=font)
    image.save(path)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--acquisition', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--fetch-pinned-baseline', action='store_true', required=True)
    args = p.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    acquisition = json.loads(args.acquisition.read_text())
    manifest = Path(acquisition['manifest'])
    snapshot = Snapshot(manifest, enabled=True, world='earth', manifest_sha256=acquisition['manifest_sha256'])
    before, info = baseline(snapshot.m['bounds_utm'], args.output)
    after = snapshot._load()
    difference = before.astype(float) - after
    # Compare a model only to the same area of the 1 m input, not survey checkpoints.
    metrics = dict(mae_metres=float(np.abs(difference).mean()),
                   p95_abs_metres=float(np.percentile(np.abs(difference), 95)),
                   p99_abs_metres=float(np.percentile(np.abs(difference), 99)),
                   rmse_metres=float(np.sqrt(np.mean(difference**2))),
                   max_abs_metres=float(np.abs(difference).max()),
                   mean_signed_metres=float(difference.mean()),
                   one_m_min=float(after.min()), one_m_max=float(after.max()),
                   slope_rms_before=float(np.sqrt(sum(g*g for g in np.gradient(before)).mean())),
                   slope_rms_after=float(np.sqrt(sum(g*g for g in np.gradient(after)).mean())))
    # Cold local cache reopen, then repeated warm native cell lookups. Block every
    # urllib call so an accidentally added network fallback fails this check.
    west, south, east, north = snapshot.m['bounds_utm']
    timings = []
    with patch('urllib.request.urlopen', side_effect=AssertionError('Offline read attempted network')):
        start = time.perf_counter()
        fresh = Snapshot(manifest, enabled=True, world='earth', manifest_sha256=acquisition['manifest_sha256'])
        fresh.sample(west + .5, north - .5)
        cold_local = time.perf_counter() - start
        for _ in range(20):
            start = time.perf_counter()
            for i in range(10000):
                fresh.sample(west + (i % 1000) + .5, north - (i % 1000) - .5)
            timings.append((time.perf_counter()-start)/10000)
    centre = Transformer.from_crs(26910, 4326, always_xy=True).transform((west+east)/2, (south+north)/2)
    results = dict(status='experimental-offline; no runtime qualification',
                   centre_lon_lat=list(centre), bounds_utm=snapshot.m['bounds_utm'],
                   native_cells=int(after.size), baseline=info,
                   lidar_cold_bytes=acquisition['cold_bytes'], metadata_bytes=acquisition['metadata_bytes'],
                   lidar_cold_seconds=acquisition['seconds'],
                   offline_transfer_bytes=0, local_cache_cold_seconds=cold_local,
                   warm_sample_median_seconds=statistics.median(timings),
                   warm_sample_batch_p95_seconds=float(np.percentile(timings, 95)),
                   comparison=metrics,
                   peak_rss_bytes=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss,
                   notes=['macOS ru_maxrss in bytes; entire comparison process, not incremental game RSS',
                          '20 batches of 10000 warm samples; p95 is batch mean, not individual lookup latency',
                          'No game generation time, frame stalls, render-thread waits or loader captures measured'])
    figure(before, after, metrics, args.output / 'before-after.png')
    (args.output / 'results.json').write_text(json.dumps(results, indent=2) + '\n')
    print(json.dumps({k:v for k,v in results.items() if k != 'baseline'}, indent=2))


if __name__ == '__main__':
    main()
