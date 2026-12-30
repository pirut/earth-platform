"""Builds ga-lidar5-v1.txt, where Geoscience Australia's 5 m lidar elevation has data, in the format coverage.py describes.

The service answers exactly 0 where it has no lidar: open sea, gaps and the country between surveys alike. The whole
raster is read once, every 128th pixel, in 30 requests one after another; each reply is kept, so a run can go on where
it stopped. Run it with a cache directory of its own; requires numpy. (c) Commonwealth of Australia (Geoscience
Australia) 2015, CC BY 4.0.

    python3 -I ga-lidar.py CACHE_DIR > ../src/main/resources/io/earthplatform/geography/globe/ga-lidar5-v1.txt
"""
import math
import struct
import sys
import time
import urllib.request
from pathlib import Path

import numpy as np

SERVICE = "https://services.ga.gov.au/gis/services/DEM_LiDAR_5m_2025/MapServer/WCSServer"
# The raster's north-west corner, its pixel and its size, as DescribeCoverage gives them.
WEST, NORTH, ACROSS, DOWN = 114.09855219640832, -9.86608416402494, 5.5063478185957097e-05, 5.16012325277870332e-05
COLUMNS, ROWS = 718787, 651083
STEP, SIDE = 128, 1024


def tiff(data):
    """The one uncompressed float band of the service's tiled TIFF; a block it leaves out is no data."""
    assert data[:4] == b"II*\0", data[:300]
    at, = struct.unpack_from("<I", data, 4)
    tags = {}
    for i in range(struct.unpack_from("<H", data, at)[0]):
        tag, kind, count = struct.unpack_from("<HHI", data, at + 2 + 12 * i)
        size = {3: 2, 4: 4}.get(kind)
        if size:
            place = at + 10 + 12 * i if size * count <= 4 else struct.unpack_from("<I", data, at + 10 + 12 * i)[0]
            tags[tag] = struct.unpack_from("<%d%s" % (count, "H" if size == 2 else "I"), data, place)
    assert (tags[256], tags[257], tags[258], tags[259], tags[339]) == ((SIDE,), (SIDE,), (32,), (1,), (3,))
    block, = tags[322]
    out = np.zeros((SIDE, SIDE), "<f4")
    for i, (offset, size) in enumerate(zip(tags[324], tags[325])):
        if offset:
            j, k = divmod(i, SIDE // block)
            out[j * block:(j + 1) * block, k * block:(k + 1) * block] = np.frombuffer(data, "<f4", block * block, offset).reshape(block, block)
    return out


def fetch(cache, column, row):
    kept = cache / f"{column}_{row}.tif"
    if not kept.exists():
        dx, dy = SIDE * STEP * ACROSS, SIDE * STEP * DOWN
        west, north = WEST + column * dx, NORTH - row * dy
        url = f"{SERVICE}?SERVICE=WCS&VERSION=1.0.0&REQUEST=GetCoverage&COVERAGE=1&CRS=EPSG:4283&FORMAT=GeoTIFF&WIDTH={SIDE}&HEIGHT={SIDE}" \
              f"&BBOX={west:.12f},{north - dy:.12f},{west + dx:.12f},{north:.12f}"
        with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "earth-platform/coverage"}), timeout=300) as reply:
            data = reply.read()
        tiff(data)
        kept.write_bytes(data)
        time.sleep(1)
    return tiff(kept.read_bytes())


def main():
    cache = Path(sys.argv[1])
    cache.mkdir(parents=True, exist_ok=True)
    cells, n = set(), 1 << 12
    for row in range(math.ceil(ROWS / STEP / SIDE)):
        for column in range(math.ceil(COLUMNS / STEP / SIDE)):
            j, i = np.nonzero(fetch(cache, column, row))
            lon = WEST + ((column * SIDE + i + 0.5) * STEP) * ACROSS
            lat = np.radians(NORTH - ((row * SIDE + j + 0.5) * STEP) * DOWN)
            x = ((lon + 180) / 360 * n).astype(int)
            y = ((1 - np.arcsinh(np.tan(lat)) / math.pi) / 2 * n).astype(int)
            cells |= set(zip(x.tolist(), y.tolist()))
    # Grow by a tile all round: a pixel read is 700 m from the next, and small surveys and edges fall between them.
    grown = {(x + dx, y + dy) for x, y in cells for dx in (-1, 0, 1) for dy in (-1, 0, 1)}
    for px, py in sorted({(x >> 4, y >> 4) for x, y in grown}):
        bits = sum(1 << (255 - (j * 16 + i)) for j in range(16) for i in range(16) if (px * 16 + i, py * 16 + j) in grown)
        print(f"{px} {py} {bits:064x}")


if __name__ == "__main__":
    main()
