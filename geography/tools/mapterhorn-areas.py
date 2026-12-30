"""Builds and checks the list of places MapterhornElevation may read.

Mapterhorn merges many surveys into one set of tiles, each under its own licence, so the list says
where every survey in or near a zoom-12 tile is one we may use. A zoom-12 tile is listed when

* Mapterhorn's own coverage index names only surveys in ALLOWED there (it counts any survey within
  1 km; the merge mixes surveys over 150 m), besides Copernicus GLO-30, its filler everywhere;
* those surveys reach all of its land, by Mapterhorn's coverage polygons: GLO-30 is a surface model
  with trees in it and may stand only for the sea and level water; and
* all of its zoom-13 and zoom-14 tiles exist in the published archives.

The list has the format of coverage.py's, without its margin of a tile all round.

    python3 -I mapterhorn-areas.py build <cache folder> > ../src/main/resources/io/earthplatform/geography/globe/mapterhorn-v1.txt
    python3 -I mapterhorn-areas.py check <cache folder> < ../src/main/resources/io/earthplatform/geography/globe/mapterhorn-v1.txt

Run check with an empty cache folder after each Mapterhorn release: it fails when a listed tile now
holds a survey outside ALLOWED, or a survey's stated licence changed or
is gone from Mapterhorn's list.
"""
import collections, gzip, http.client, io, json, os, struct, sys, threading, time
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlsplit

import numpy as np
from PIL import Image, ImageDraw

DOWNLOAD, TILES = "https://download.mapterhorn.com/", "https://tiles.mapterhorn.com/"
POLYGONS = "https://single-archive-tiles.mapterhorn.com/coverage/"
CELL, WORK = 12, 10
FILLER = "glo30"
# Each survey's licence as Mapterhorn's list words it, whole, version and all. What it stands for was read on each
# publisher's own licence page or open data record on 2026-12-29. Any other wording needs a new look.
REVIEWED = {
    "CC-BY-4.0":
        "at1 debremen",
    "CC-BY-4.0: Land Kärnten - data.gv.at":
        "at10",
    "Creative Commons Namensnennung 4.0 International (CC BY 4.0)":
        "atburgenland atoberoesterreich atsalzburg",
    "CC-BY 4.0":
        "cz",
    "CC BY 4.0":
        "dk no nz debayern demv deniedersachsen desh es2a es2b es2c es5a es5b es5c es5d esmdt50a esmdt50b "
        "esmdt50c esmdt50d",
    "Attribution 4.0 International (CC BY 4.0)":
        "fi",
    "CC0":
        "lu",
    "Datenlizenz Deutschland - Zero - Version 2.0":
        "deberlin dehessen denrw",
    "Datenlizenz Deutschland - Namensnennung - Version 2.0":
        "debrandenburg debw debw025 dehamburg desachsen desachsenanhalt dethueringen",
    "DL-DE->BY-2.0":
        "derlp",
    "Datenlizenz Deutschland – Namensnennung – Version 2.0":
        "desaarland",
}
ALLOWED = {survey: licence for licence, surveys in REVIEWED.items() for survey in surveys.split()}
FILLER_LICENCE = "COPERNICUS full, free and open license"
# Land without a survey allowed in a tile, of its 128 x 128 pixels: the polygons are simplified.
SLIVERS = 32

local = threading.local()


def get(url, first=None, length=None, tries=4):
    parts = urlsplit(url)
    headers = {"User-Agent": "earth-platform/coverage"}
    if first is not None:
        headers["Range"] = "bytes=%d-%d" % (first, first + length - 1)
    kept = local.__dict__.setdefault("kept", {})
    for attempt in range(tries):
        try:
            if parts.netloc not in kept:
                kept[parts.netloc] = http.client.HTTPSConnection(parts.netloc, timeout=30)
            kept[parts.netloc].request("GET", parts.path, headers=headers)
            answer = kept[parts.netloc].getresponse()
            body = answer.read()
            if answer.status in (200, 206):
                return gzip.decompress(body) if answer.getheader("Content-Encoding") == "gzip" else body
            if answer.status in (204, 404):
                return None
            problem = "HTTP %d" % answer.status
        except (OSError, http.client.HTTPException) as failure:
            problem = repr(failure)
        kept.pop(parts.netloc, None)
        time.sleep(2 ** attempt)
    raise IOError(url + ": " + problem)


def cached(folder, name, load):
    path = os.path.join(folder, name)
    if os.path.exists(path):
        with open(path, "rb") as f:
            return f.read() or None
    body = load()
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path + ".part", "wb") as f:
        f.write(body or b"")
    os.replace(path + ".part", path)
    return body


def varint(data, at):
    value = shift = 0
    while True:
        byte = data[at]
        at += 1
        value |= (byte & 127) << shift
        shift += 7
        if byte < 128:
            return value, at


class Archive:
    """The directories of a PMTiles version 3 archive."""

    def __init__(self, read):
        self.read = read
        head = read(0, 127)
        if head[:8] != b"PMTiles\x03":
            raise IOError("Not a PMTiles 3 archive")
        self.root, self.root_size, _, _, self.leaves, _, self.data = struct.unpack("<7Q", head[8:64])
        self.zipped = head[97] == 2

    def directory(self, offset, size):
        data = self.read(offset, size)
        if self.zipped:
            data = gzip.decompress(data)
        count, at = varint(data, 0)
        columns = []
        for _ in range(4):
            column = []
            for _ in range(count):
                value, at = varint(data, at)
                column.append(value)
            columns.append(column)
        steps, runs, sizes, offsets = columns
        tile = place = 0
        for i in range(count):
            tile += steps[i]
            place = place + sizes[i - 1] if i and offsets[i] == 0 else offsets[i] - 1
            yield tile, runs[i], sizes[i], place

    def entries(self, first, last):
        """Entries (tile id, run, offset, size) touching tile ids first up to last."""
        def walk(offset, size):
            listed = list(self.directory(offset, size))
            for k, (tile, run, length, place) in enumerate(listed):
                if run == 0:
                    if tile < last and (k + 1 == len(listed) or listed[k + 1][0] > first):
                        yield from walk(self.leaves + place, length)
                elif tile < last and tile + run > first:
                    yield tile, run, self.data + place, length
        return walk(self.root, self.root_size)


def base(zoom):
    return (4 ** zoom - 1) // 3


def position(zoom, ids):
    """x and y of tile ids along the archive's Hilbert curve."""
    t = np.asarray(ids, np.int64) - base(zoom)
    x, y = np.zeros_like(t), np.zeros_like(t)
    for level in range(zoom):
        s = 1 << level
        rx, ry = t >> 1 & 1, (t ^ t >> 1) & 1
        flip, turn = (ry == 0) & (rx == 1), ry == 0
        x, y = np.where(flip, s - 1 - x, x), np.where(flip, s - 1 - y, y)
        x, y = np.where(turn, y, x), np.where(turn, x, y)
        x, y, t = x + s * rx, y + s * ry, t >> 2
    return x, y


def candidates(index):
    """Zoom-12 tiles where the coverage index names only allowed surveys, and all surveys it names there."""
    archive = Archive(lambda offset, size: index[offset:offset + size])
    named, cells, seen = {}, {}, collections.Counter()
    first, end = base(CELL), base(CELL + 1)
    for tile, run, offset, size in archive.entries(first, end):
        # A run may start in the zoom before or end in the one after.
        tile, run = max(tile, first), min(tile + run, end) - max(tile, first)
        if offset not in named:
            named[offset] = frozenset(json.loads(index[offset:offset + size]))
        surveys = named[offset] - {FILLER}
        seen[surveys] += run
        if surveys and surveys <= ALLOWED.keys():
            for x, y in zip(*position(CELL, np.arange(tile, tile + run))):
                cells[int(x), int(y)] = surveys
    return cells, seen


def fields(data):
    at = 0
    while at < len(data):
        tag, at = varint(data, at)
        if tag & 7 == 2:
            size, at = varint(data, at)
            yield tag >> 3, data[at:at + size]
            at += size
        elif tag & 7 == 0:
            value, at = varint(data, at)
            yield tag >> 3, value
        else:
            at += 8 if tag & 7 == 1 else 4


def packed(data):
    at, out = 0, []
    while at < len(data):
        value, at = varint(data, at)
        out.append(value)
    return out


def surveyed(tile):
    """512 x 512 pixels of a vector tile: where the polygons of allowed surveys lie."""
    out = np.zeros((512, 512), bool)
    for number, layer in fields(tile or b""):
        if number != 3:
            continue
        parts = collections.defaultdict(list)
        for key, value in fields(layer):
            parts[key].append(value)
        extent = parts[5][0] if parts[5] else 4096
        values = [next((v.decode() for k, v in fields(value) if k == 1), "") for value in parts[4]]
        drawn = {}
        for feature in parts[2]:
            feature = dict(fields(feature))
            survey = values[packed(feature[2])[1]]
            if survey not in ALLOWED:
                continue
            if survey not in drawn:
                drawn[survey] = Image.new("1", (512, 512))
            draw = ImageDraw.Draw(drawn[survey])
            commands, at, x, y, ring = packed(feature[4]), 0, 0, 0, []
            while at < len(commands):
                command, count = commands[at] & 7, commands[at] >> 3
                at += 1
                if command == 7:
                    area = sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(ring, ring[1:] + ring[:1]))
                    if len(ring) > 2:
                        draw.polygon([(px * 512 / extent, py * 512 / extent) for px, py in ring], fill=int(area > 0))
                    continue
                for _ in range(count):
                    dx, dy = commands[at], commands[at + 1]
                    at += 2
                    x, y = x + (dx >> 1 ^ -(dx & 1)), y + (dy >> 1 ^ -(dy & 1))
                    ring = [(x, y)] if command == 1 else ring + [(x, y)]
        for image in drawn.values():
            out |= np.asarray(image)
    return out


def around(values, join):
    """Joins each pixel with the eight around it, edges standing in for pixels past them."""
    grown = np.pad(values, 1, mode="edge")
    return join.reduce([grown[1 + j:513 + j, 1 + i:513 + i] for j in (-1, 0, 1) for i in (-1, 0, 1)])


def unsurveyed(folder, tile, cells):
    """The cells of a zoom-10 tile whose land the allowed surveys do not reach."""
    x, y = tile
    vector = cached(folder, "polygons/%d-%d.mvt" % tile, lambda: get("%s%d/%d/%d.mvt" % (POLYGONS, WORK, x, y)))
    bare = ~around(surveyed(vector), np.logical_or)
    blocks = [(cx, cy, np.s_[(cy & 3) * 128:(cy & 3) * 128 + 128, (cx & 3) * 128:(cx & 3) * 128 + 128]) for cx, cy in cells]
    if not any(bare[block].sum() > SLIVERS for _, _, block in blocks):
        return []
    picture = cached(folder, "heights/%d-%d.webp" % tile, lambda: get("%s%d/%d/%d.webp" % (TILES, WORK, x, y)))
    rgb = np.asarray(Image.open(io.BytesIO(picture)).convert("RGB")).astype(np.int64)
    code = rgb[..., 0] << 16 | rgb[..., 1] << 8 | rgb[..., 2]
    level = around(code, np.maximum) == around(code, np.minimum)
    land = bare & ~level & (code != 1 << 23)
    return [(cx, cy) for cx, cy, block in blocks if land[block].sum() > SLIVERS]


def published(folder, cells):
    """The cells all of whose zoom-13 and zoom-14 tiles are in Mapterhorn's archives."""
    urls = {item["name"]: item["url"] for item in json.loads(cached(folder, "download_urls.json", lambda: get(DOWNLOAD + "download_urls.json")))["items"]}
    parents = collections.defaultdict(set)
    for x, y in cells:
        parents[x >> 6, y >> 6].add((x, y))

    order = {(int(x), int(y)): k for k, (x, y) in enumerate(zip(*position(6, np.arange(base(6), base(7)))))}

    def one(parent):
        name = "6-%d-%d.pmtiles" % parent
        if name not in urls:
            return set()
        archive = Archive(lambda offset, size: cached(folder, "archives/%s/%d-%d" % (name, offset, size), lambda: get(urls[name], offset, size)))
        found = {}
        for zoom in (13, 14):
            side, shift = 1 << zoom - 6, zoom - CELL
            there = np.zeros((side, side), bool)
            # A zoom-6 tile's children are one unbroken stretch of the curve.
            n = 4 ** (zoom - 6)
            first = order[parent] * n + base(zoom)
            ids = [k for tile, run, _, _ in archive.entries(first, first + n) for k in range(max(tile, first), min(tile + run, first + n))]
            x, y = position(zoom, ids)
            there[y & side - 1, x & side - 1] = True
            found[zoom] = there.reshape(64, 1 << shift, 64, 1 << shift).all(axis=(1, 3))
        return {(x, y) for x, y in parents[parent] if found[13][y & 63, x & 63] and found[14][y & 63, x & 63]}

    with ThreadPoolExecutor(12) as pool:
        return set().union(*pool.map(one, sorted(parents)))


def licences(folder):
    """Surveys a listed tile may hold, the filler too, that Mapterhorn's list lacks or words another licence for."""
    listed = {s["source"]: s["license"] for s in json.loads(cached(folder, "attribution.json", lambda: get(DOWNLOAD + "attribution.json")))}
    return ["%s: %s" % (survey, listed.get(survey, "not in attribution.json"))
            for survey, licence in {**ALLOWED, FILLER: FILLER_LICENCE}.items() if listed.get(survey) != licence]


def build(folder):
    say = lambda *words: print(*words, file=sys.stderr, flush=True)
    changed = licences(folder)
    if changed:
        raise SystemExit("Licence changed or gone: " + "; ".join(changed))
    cells, _ = candidates(cached(folder, "coverage-index.pmtiles", lambda: get(DOWNLOAD + "coverage-index.pmtiles")))
    say(len(cells), "tiles hold only allowed surveys")
    parents = collections.defaultdict(list)
    for x, y in cells:
        parents[x >> 2, y >> 2].append((x, y))
    with ThreadPoolExecutor(24) as pool:
        for bad in pool.map(lambda parent: unsurveyed(folder, parent, parents[parent]), sorted(parents)):
            for cell in bad:
                del cells[cell]
    say(len(cells), "of them have all their land surveyed")
    kept = published(folder, cells)
    say(len(kept), "of them are published to zoom 14")
    count = collections.Counter(survey for cell in kept for survey in cells[cell])
    say(", ".join("%s %d" % item for item in sorted(count.items())))
    rows = collections.defaultdict(int)
    for x, y in kept:
        rows[x >> 4, y >> 4] |= 1 << 255 - ((y & 15) * 16 + (x & 15))
    for (x, y), bits in sorted(rows.items()):
        print("%d %d %064x" % (x, y, bits))


def check(folder):
    cells, _ = candidates(cached(folder, "coverage-index.pmtiles", lambda: get(DOWNLOAD + "coverage-index.pmtiles")))
    problems, listed = licences(folder), 0
    for line in sys.stdin:
        x, y, bits = line.split()
        x, y, bits = int(x) * 16, int(y) * 16, int(bits, 16)
        for k in range(256):
            if bits >> 255 - k & 1:
                listed += 1
                if (x + k % 16, y + k // 16) not in cells:
                    problems.append("12/%d/%d now holds a survey that is not allowed" % (x + k % 16, y + k // 16))
    if not listed:
        problems.append("No list on standard input")
    if problems:
        raise SystemExit("\n".join(problems))
    print(listed, "tiles hold only allowed surveys")


if __name__ == "__main__":
    {"build": build, "check": check}[sys.argv[1]](sys.argv[2])
