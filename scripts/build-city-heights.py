#!/usr/bin/env python3
# /// script
# requires-python = ">=3.12"
# dependencies = ["numpy==2.5.5", "scipy==1.18.1", "laspy==2.7.0", "lazrs==0.9.0"]
# ///
"""Build coverage v1 offline from cached official USGS 3DEP EPT nodes.

uv run scripts/build-city-heights.py --cache /path/to/FL_Peninsular_FDEM_PalmBeach_2019

Cache EPT paths with '/' replaced by '_'. No network, footprints or OSM data
are read. --verify-sample checks the earlier extraction independently of packing.
The companion resource .txt documents the on-disk format and survey coverage.
"""

import argparse
import gzip
import hashlib
import io
import json
import math
from pathlib import Path
import struct

import laspy
import numpy as np
from scipy.spatial import cKDTree


SOURCE = "https://s3-us-west-2.amazonaws.com/usgs-lidar-public/FL_Peninsular_FDEM_PalmBeach_2019/"
WINDOW = (-8913027.876983136, 3085742.7328653466,
          -8910657.876983136, 3089382.7328653466)
CELL = 4.0
MAX_DEPTH = 8


def extract(cache):
    """Follow EPT hierarchy redirects, including all ancestors of level-8 nodes."""
    metadata = json.loads((cache / "ept.json").read_text())
    if metadata["srs"]["horizontal"] != "3857" or metadata["dataType"] != "laszip":
        raise ValueError("Expected EPSG:3857 LASzip EPT")
    bounds = metadata["bounds"]
    digest = hashlib.sha256()
    inputs = set()

    def read(relative):
        path = cache / relative.replace("/", "_")
        data = path.read_bytes()  # A missing selected node must fail, never shorten coverage.
        inputs.add((relative, hashlib.sha256(data).hexdigest()))
        return data

    read("ept.json")

    def intersects(key):
        depth, x, y, z = map(int, key.split("-"))
        if depth > MAX_DEPTH:
            return False
        lo = [bounds[i] + (bounds[i+3] - bounds[i]) * v / (1 << depth)
              for i, v in enumerate((x, y, z))]
        hi = [lo[i] + (bounds[i+3] - bounds[i]) / (1 << depth) for i in range(3)]
        return (hi[0] >= WINDOW[0] and lo[0] <= WINDOW[2]
                and hi[1] >= WINDOW[1] and lo[1] <= WINDOW[3]
                and hi[2] >= 1 and lo[2] <= 350)

    pages, seen, nodes = ["0-0-0-0"], set(), set()
    while pages:
        page = pages.pop()
        if page in seen:
            continue
        seen.add(page)
        hierarchy = json.loads(read(f"ept-hierarchy/{page}.json"))
        for key, count in sorted(hierarchy.items()):
            if intersects(key):
                if count == -1:
                    pages.append(key)
                elif count > 0:
                    nodes.add(key)
    pieces = []
    for key in sorted(nodes):
        cloud = laspy.read(io.BytesIO(read(f"ept-data/{key}.laz")))
        x, y = np.asarray(cloud.x), np.asarray(cloud.y)
        keep = ((x >= WINDOW[0]) & (x < WINDOW[2])
                & (y >= WINDOW[1]) & (y < WINDOW[3]))
        pieces.append(np.column_stack((x[keep], y[keep], np.asarray(cloud.z)[keep],
                                       np.asarray(cloud.classification)[keep])))
    for relative, sha in sorted(inputs):
        digest.update(f"{relative} {sha}\n".encode())
    return np.concatenate(pieces), len(nodes), digest.hexdigest()


def rasterize(points):
    width = math.ceil((WINDOW[2] - WINDOW[0]) / CELL)
    height = math.ceil((WINDOW[3] - WINDOW[1]) / CELL)
    ground = points[points[:, 3] == 2, :3]
    roofs = points[points[:, 3] == 6, :3]
    # Eight nearby surveyed ground returns; never use an absolute roof elevation.
    distance, near = cKDTree(ground[:, :2]).query(roofs[:, :2], k=8, workers=1)
    relative = roofs[:, 2] - np.median(ground[near, 2], axis=1)
    keep = (distance[:, -1] <= 50) & (relative >= 2) & (relative <= 350)
    roofs, relative = roofs[keep], relative[keep]
    xy = np.floor((roofs[:, :2] - WINDOW[:2]) / CELL).astype(int)
    cell = xy[:, 1] * width + xy[:, 0]
    order = np.argsort(cell, kind="stable")
    ids, start, count = np.unique(cell[order], return_index=True, return_counts=True)
    values = relative[order]
    raster = np.zeros(width * height, dtype=np.uint16)
    for key, first, size in zip(ids, start, count):
        if size < 2:
            continue
        sample = np.sort(values[first:first+size])
        # Ignore mixed wall/roof cells and isolated high returns at roof edges.
        if np.quantile(sample, .9) - np.quantile(sample, .1) > 8:
            continue
        raster[key] = math.floor(float(np.quantile(sample, .6)) * 10 + .5)
    raster = raster.reshape(height, width)
    padded = np.pad(raster.astype(int), 1)
    support = np.zeros_like(raster, dtype=np.uint8)
    for dy in range(3):
        for dx in range(3):
            if dx == dy == 1:
                continue
            neighbour = padded[dy:dy+height, dx:dx+width]
            support += (neighbour > 0) & (np.abs(neighbour - raster) <= 40)
    raster[support < 2] = 0
    return raster


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--verify-sample", type=Path)
    parser.add_argument("--output", type=Path, default=Path(__file__).resolve().parents[1]
                        / "geography/src/main/resources/io/earthplatform/geography/globe/city-heights-3dep-v1.bin.gz")
    args = parser.parse_args()
    points, nodes, digest = extract(args.cache)
    if args.verify_sample:
        saved = np.load(args.verify_sample, allow_pickle=False)
        def ordered(p):
            return p[np.lexsort(tuple(p[:, i] for i in (3, 2, 1, 0)))]
        np.testing.assert_array_equal(ordered(points), ordered(saved))
        print(f"Verified all {len(points):,} extracted points against saved sample")
    raster = rasterize(points)
    height, width = raster.shape
    payload = (struct.pack(">4sdddii", b"CHV1", *WINDOW[:2], CELL, width, height)
               + raster.astype(">u2").tobytes())
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("wb") as file:
        with gzip.GzipFile(filename="", fileobj=file, mode="wb", mtime=0, compresslevel=9) as packed:
            packed.write(payload)
    sha = hashlib.sha256(args.output.read_bytes()).hexdigest()
    args.output.with_name(args.output.name.removesuffix(".bin.gz") + ".txt").write_text(
        f"""City roof heights, coverage v1
Source: {SOURCE}
Edition: FL_Peninsular_FDEM_PalmBeach_2019 (2019 survey), EPT levels 0..{MAX_DEPTH}.
USGS 3DEP public-domain lidar only. No map geometry or OSM-derived data.
Coverage window EPSG:3857: {', '.join(map(str, WINDOW))}.
Area: central West Palm Beach, Florida; this first coverage is intentionally limited.
Resolution: {CELL:g} projected metres (about 3.57 ground metres at 26.7 N).
Dimensions: {width} columns by {height} rows, southwest origin, rows increase north.
Format: gzip; big-endian CHV1 magic (4 bytes), southwest X/Y and cell size
(three float64), width/height (two int32), then row-major unsigned int16
height decimetres above nearby surveyed ground. Zero means unknown.
Only class 6 building returns minus the median of eight class 2 ground
returns within 50 projected metres; heights outside 2..350 m are discarded.
Cells need two returns, a 10th..90th percentile spread <=8 m, and two adjacent
cells within 4 m. Cell height is the 60th percentile rounded to decimetres.
No hole filling, extrapolation, vegetation or unclassified returns.
For missing heights, the generator takes the 75th percentile of supported
cells inside the footprint, excluding courtyards. Distinct groups of roof
heights can also separate upper towers from a shared podium while keeping
the maximum mapped height.
Unknown coverage retains the generator's existing fallback. Survey age, roof
setbacks, sparse sampling and map alignment can limit individual estimates.
Rebuild (pinned script dependencies): uv run scripts/build-city-heights.py
--cache /path/to/FL_Peninsular_FDEM_PalmBeach_2019
The cache uses EPT paths with '/' replaced by '_'; missing selected files fail.
Input nodes: {nodes}; points in window: {len(points)}.
SHA-256 of sorted 'EPT-relative-path SHA-256\\n' input manifest: {digest}
Packed SHA-256: {sha}
""", encoding="utf-8")
    print(f"{nodes} nodes, {len(points):,} points; {width}x{height}; "
          f"{np.count_nonzero(raster):,} known cells; {args.output.stat().st_size:,} bytes; SHA-256 {sha}")


if __name__ == "__main__":
    main()
