#!/usr/bin/env python3
"""Packs Natural Earth's 1:10m country borders (public domain) into src/main/resources/earthplatform/countries.bin.

usage: countries.py ne_10m_admin_0_countries.geojson countryInfo.txt
Get the borders from https://github.com/nvkelso/natural-earth-vector (geojson/ne_10m_admin_0_countries.geojson)
and countryInfo.txt from https://download.geonames.org/export/dump/ (the same file towns.py reads).

The 1:10m borders replaced the 1:50m ones in build 89 (#310): along rivers such as the Danube the 1:50m line
runs a few kilometres off, which put whole border towns in the neighbour. To keep the file small, points are
rounded to 1/1000 degree (about 110 m, finer than the 1:10m line is drawn) and coasts, which no other country
shares, are thinned to within 0.002 degree (about 220 m); land borders, whose points two countries share, keep
every point, so neighbours still meet without gaps. On GeoNames border villages this names the same country as
the full 1:10m file, and on towns within 2 km of a coast or border it differs for under 1 in 100.

Format, gzip compressed: "EPC3", country count (varint); per country its English name (varint length, UTF-8),
the name GeoNames gives the same country in countryInfo.txt, as towns.bin's regions end with (varint length,
UTF-8; empty when Natural Earth's unit has no ISO code, as disputed areas and bases), ring count (varint), and
per ring the point count (varint) then longitude and latitude in 1/1000 degree, each as a zigzag varint delta
from the ring's previous point (the first from 0, 0).
"""
import collections, gzip, json, sys, pathlib

UNIT = 1000        # points per degree
COAST = 2          # coast thinning tolerance, in units (0.002 degree)

def varint(out, n):
    while True:
        b = n & 0x7F
        n >>= 7
        if n: out.append(b | 0x80)
        else: out.append(b); return

def zigzag(n): return (n << 1) ^ (n >> 63)

def text(out, s):
    varint(out, len(s)); out += s

def thin(points, tolerance):
    """Douglas-Peucker: the points of a run that keep it within tolerance of the original line."""
    if len(points) < 3: return points
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        a, b = stack.pop()
        (x1, y1), (x2, y2) = points[a], points[b]
        dx, dy = x2 - x1, y2 - y1
        length = dx * dx + dy * dy or 1e-12
        best, at = -1, -1
        for i in range(a + 1, b):
            x, y = points[i]
            t = max(0, min(1, ((x - x1) * dx + (y - y1) * dy) / length))
            ex, ey = x1 + t * dx - x, y1 + t * dy - y
            d = ex * ex + ey * ey
            if d > best: best, at = d, i
        if at >= 0 and best > tolerance * tolerance:
            keep[at] = True
            stack += [(a, at), (at, b)]
    return [p for p, k in zip(points, keep) if k]

def coasts_thinned(ring, owners):
    """A closed ring with its coast runs (between points only this country has) thinned; shared points all kept."""
    body = ring[:-1] if len(ring) > 1 and ring[0] == ring[-1] else ring
    n = len(body)
    if n < 5: return ring
    anchors = sorted(i for i, p in enumerate(body) if owners[p] > 1) or [0, n // 2]
    out = []
    for k, a in enumerate(anchors):
        b = anchors[(k + 1) % len(anchors)]
        run = [body[(a + j) % n] for j in range(((b - a) % n or n) + 1)]
        coast = all(owners[p] <= 1 for p in run[1:-1])
        out.extend((thin(run, COAST) if coast else run)[:-1])
    return out + [out[0]]

def main():
    data = json.load(open(sys.argv[1], encoding="utf-8"))
    geonames = {}
    for line in open(sys.argv[2], encoding="utf-8"):
        if line.startswith("#"): continue
        parts = line.rstrip("\n").split("\t")
        geonames[parts[0]] = parts[4]
    features = data["features"]
    owners = collections.Counter()
    rings_of = []
    for f in features:
        geom = f["geometry"]
        polygons = geom["coordinates"] if geom["type"] == "MultiPolygon" else [geom["coordinates"]]
        rings = []
        for ring in (ring for polygon in polygons for ring in polygon):
            points = []
            for lon, lat in ring:
                p = (round(lon * UNIT), round(lat * UNIT))
                if not points or points[-1] != p: points.append(p)
            rings.append(points)
        for p in {p for ring in rings for p in ring}: owners[p] += 1
        rings_of.append(rings)
    out = bytearray(b"EPC3")
    varint(out, len(features))
    total = 0
    for f, rings in zip(features, rings_of):
        props = f["properties"]
        text(out, (props.get("NAME_EN") or props["NAME"]).encode("utf-8"))
        iso = props.get("ISO_A2_EH") or props.get("ISO_A2") or ""
        text(out, geonames.get(iso, "").encode("utf-8"))
        varint(out, len(rings))
        for ring in rings:
            points = coasts_thinned(ring, owners)
            total += len(points)
            varint(out, len(points))
            px = py = 0
            for x, y in points:
                varint(out, zigzag(x - px)); varint(out, zigzag(y - py)); px, py = x, y
    target = pathlib.Path(__file__).resolve().parent.parent / "src/main/resources/earthplatform/countries.bin"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(gzip.compress(bytes(out), 9, mtime=0))
    print(target, target.stat().st_size, "bytes,", len(features), "countries,", total, "points")

main()
