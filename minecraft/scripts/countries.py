#!/usr/bin/env python3
"""Packs Natural Earth's 1:10m country borders (public domain) into src/main/resources/earthplatform/countries.bin.

usage: countries.py ne_10m_admin_0_countries.geojson countryInfo.txt
Get the borders from https://github.com/nvkelso/natural-earth-vector (geojson/ne_10m_admin_0_countries.geojson)
and countryInfo.txt from https://download.geonames.org/export/dump/ (the same file towns.py reads).

The 1:10m borders replaced the 1:50m ones in build 89 (#310): along rivers such as the Danube the 1:50m line
runs a few kilometres off, which put whole border towns in the neighbour. They cost about 1.25 MB more in the jar.

Format, gzip compressed: "EPC2", country count (varint); per country its English name (varint length, UTF-8),
the name GeoNames gives the same country in countryInfo.txt, as towns.bin's regions end with (varint length,
UTF-8; empty when Natural Earth's unit has no ISO code, as disputed areas and bases), ring count (varint), and
per ring the point count (varint) then longitude and latitude in 1/10000 degree, each as a zigzag varint delta
from the ring's previous point (the first from 0, 0).
"""
import gzip, json, sys, pathlib

def varint(out, n):
    while True:
        b = n & 0x7F
        n >>= 7
        if n: out.append(b | 0x80)
        else: out.append(b); return

def zigzag(n): return (n << 1) ^ (n >> 63)

def text(out, s):
    varint(out, len(s)); out += s

def main():
    data = json.load(open(sys.argv[1], encoding="utf-8"))
    geonames = {}
    for line in open(sys.argv[2], encoding="utf-8"):
        if line.startswith("#"): continue
        parts = line.rstrip("\n").split("\t")
        geonames[parts[0]] = parts[4]
    out = bytearray(b"EPC2")
    features = data["features"]
    varint(out, len(features))
    for f in features:
        props = f["properties"]
        text(out, (props.get("NAME_EN") or props["NAME"]).encode("utf-8"))
        iso = props.get("ISO_A2_EH") or props.get("ISO_A2") or ""
        text(out, geonames.get(iso, "").encode("utf-8"))
        geom = f["geometry"]
        polygons = geom["coordinates"] if geom["type"] == "MultiPolygon" else [geom["coordinates"]]
        rings = [ring for polygon in polygons for ring in polygon]
        varint(out, len(rings))
        for ring in rings:
            points = []
            for lon, lat in ring:
                p = (round(lon * 10000), round(lat * 10000))
                if not points or points[-1] != p: points.append(p)
            varint(out, len(points))
            px = py = 0
            for x, y in points:
                varint(out, zigzag(x - px)); varint(out, zigzag(y - py)); px, py = x, y
    target = pathlib.Path(__file__).resolve().parent.parent / "src/main/resources/earthplatform/countries.bin"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(gzip.compress(bytes(out), 9, mtime=0))
    print(target, target.stat().st_size, "bytes,", len(features), "countries")

main()
