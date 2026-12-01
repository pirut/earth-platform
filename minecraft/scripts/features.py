#!/usr/bin/env python3
"""Packs GeoNames' well-known natural features (CC BY 4.0) into src/main/resources/earthplatform/features.bin.

usage: features.py allCountries.txt alternateNamesV2.txt admin1CodesASCII.txt countryInfo.txt [limit]
Get the inputs from https://download.geonames.org/export/dump/ (allCountries.zip and alternateNamesV2.zip hold
the first two; the other two are the files towns.py reads).

A feature is kept when it is a lake, waterfall, glacier, mountain, peak, volcano, island, canyon, park or one of
the other kinds in KINDS below, and English Wikipedia has a page on it (GeoNames links the page in its alternate
names): that is what makes it well known. Rivers are left out, since GeoNames gives each one a single point, as
are seas, which are nowhere to stand. Every waterfall, glacier, volcano, canyon, park and the other kinds in ALWAYS is
kept; lakes, mountains, peaks and islands fill the rest of `limit` (default 20,000), those with the most names in
other languages first. The file lists them best known first.

Format: the same as towns.bin (see towns.py), "EPT1", with the features in place of towns, best known first.
"""
import gzip, re, sys, pathlib, unicodedata

KINDS = {
    "H": {"LK", "LKS", "LKN", "LKNI", "LKSN", "LKC", "LKO", "LGN", "LGNS", "FLLS", "FLLSX", "GLCR", "GYSR", "FJD", "FJDS",
          "BAY", "SD", "RF", "RFC", "SPNG", "SPNT", "SWMP", "MRSH", "BOG", "SINK", "PAN"},
    "T": {"MT", "MTS", "PK", "PKS", "VLC", "ISL", "ISLS", "ATOL", "CNYN", "GRGE", "VAL", "PASS", "CAPE", "PEN", "PLAT",
          "PLN", "CLF", "CRTR", "CRQ", "DSRT", "DUNE", "ERG", "PAN", "SALT", "MESA", "BUTE", "RDGE", "RK", "RKS", "NTK",
          "CAVE", "ARCH"},
    "L": {"PRK", "RESN"},
}
# Kinds so few, and so much what a player looks for, that every one with a page is kept; the many lakes, mountains,
# peaks, islands, bays, capes and ridges fill the rest of the limit, best known first.
ALWAYS = {"FLLS", "FLLSX", "GLCR", "GYSR", "FJD", "FJDS", "LGN", "LGNS", "RF", "RFC", "SINK", "PAN", "VLC", "ATOL", "CNYN",
          "GRGE", "CRTR", "CRQ", "DSRT", "DUNE", "ERG", "SALT", "MESA", "BUTE", "RK", "RKS", "CAVE", "ARCH", "PLAT", "CLF",
          "PRK", "RESN", "MTS", "PLN", "LKN", "LKNI", "LKSN", "SPNT", "PASS", "VAL", "PEN", "SWMP", "MRSH", "BOG"}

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
    features_file, alternates_file, admin_file, country_file = sys.argv[1:5]
    limit = int(sys.argv[5]) if len(sys.argv) > 5 else 20000
    linked = set()
    for line in open(alternates_file, encoding="utf-8"):
        p = line.split("\t", 4)
        if len(p) > 3 and p[2] == "link" and "en.wikipedia.org" in p[3]: linked.add(p[1])
    states = {}
    for line in open(admin_file, encoding="utf-8"):
        code, name = line.rstrip("\n").split("\t")[:2]
        states[code] = name
    countries = {}
    for line in open(country_file, encoding="utf-8"):
        if line.startswith("#"): continue
        parts = line.rstrip("\n").split("\t")
        countries[parts[0]] = parts[4]
    found = []
    for line in open(features_file, encoding="utf-8"):
        p = line.rstrip("\n").split("\t")
        if p[0] not in linked or p[7] not in KINDS.get(p[6], ()): continue
        name, ascii_name, lat, lon, cc, admin1 = p[1], p[2], float(p[4]), float(p[5]), p[8], p[10]
        # The key is the name with its accents off when that leaves plain letters, otherwise GeoNames' ASCII name.
        bare = "".join(c for c in unicodedata.normalize("NFD", name) if not unicodedata.combining(c))
        key = re.sub("[^a-z0-9]", "", (bare if bare.isascii() else ascii_name).lower())
        if not key or abs(lat) > 80: continue
        country = countries.get(cc, cc)
        if not country: continue  # seas and other features in no country
        state = states.get(cc + "." + admin1)
        region = state + ", " + country if state and state != name and state != country else country
        names = len([n for n in p[3].split(",") if n]) if p[3] else 0
        found.append((-names, name, key, region, round(lat * 1000), round(lon * 1000), p[7] in ALWAYS))
    found.sort()
    always = sum(1 for f in found if f[6])
    rest = max(0, limit - always)
    found = [f[:6] for f in found if f[6] or (rest := rest - 1) >= 0]
    regions = {}
    for f in found: regions.setdefault(f[3], len(regions))
    out = bytearray(b"EPT1")
    varint(out, len(regions))
    for region in regions: text(out, region.encode("utf-8"))
    varint(out, len(found))
    for _, name, key, region, lat, lon in found:
        text(out, name.encode("utf-8"))
        text(out, b"" if name.isascii() and key == re.sub("[^a-z0-9]", "", name.lower()) else key.encode("ascii"))
        varint(out, regions[region])
        varint(out, zigzag(lat)); varint(out, zigzag(lon))
    target = pathlib.Path(__file__).resolve().parent.parent / "src/main/resources/earthplatform/features.bin"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(gzip.compress(bytes(out), 9, mtime=0))
    print(target, target.stat().st_size, "bytes,", len(found), "features")

main()
