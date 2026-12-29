#!/usr/bin/env python3
"""Download and pack Iceland's mapped rivers for the game.

Input: IS 50V Vatnafar 1:50,000, release 29.01.2025, Natural Science Institute of
Iceland (Natturufraedistofnun), CC BY 4.0.
https://gatt.natt.is/geonetwork/srv/api/records/83E61CBF-8498-4259-A40C-3B628EA34FB7

Usage: iceland-rivers.py [--cache DIR] OUTPUT.bin.gz

Kept: river and stream lines, and river areas, turned into centre lines with the width
of the area; waterfall and rapids points. Dropped: ditches and canals, lakes, glaciers,
islands, man-made water, springs. Coordinates are rounded and lines simplified.

Pages and height tiles already in the cache are not downloaded again, so an interrupted
run resumes. The output depends only on the cached files (and the library versions).
Requires numpy 2.6, scipy 1.18, shapely 2.2 and pillow 13.

Flow direction: the map's vertex order is not reliably downstream (about six lines in ten
agree with the heights), and areas carry none. So the direction comes from the network:
each connected set of rivers drains to its lowest end and to any end at sea level.
Heights are the AWS Terrain Tiles "terrarium" set, which the game also reads; none is
stored.
"""
import argparse
import collections
import gzip
import heapq
import io
import json
import math
import os
import random
import struct
import time
import urllib.parse
import urllib.request
from pathlib import Path

import numpy as np
import shapely
from PIL import Image
from scipy.sparse import coo_matrix
from scipy.sparse.csgraph import connected_components, dijkstra
from scipy.spatial import Voronoi, cKDTree

WFS = "https://gis.natt.is/geoserver/wfs"
RELEASE = "IS 50V, útgáfa 29.01.2025"
USER_AGENT = "river-pack-tool/1.0"
PAGE = 5000
# Coordinates are asked for in Web Mercator: the server rounds to four decimals, which in
# degrees would be about ten metres of error.
LAYERS = {
    "vatnafar_linur": "objectid,fitjuflokkur,yfirbordsvatn,bakkarmidlina,skurhlu,ahrifmanna,adstodarlina,gagnasafn,geom",
    "vatnafar_flakar": "objectid,fitjuflokkur,yfirbordsvatn,lega,ahrifmanna,haeddypimetrar,nrstoduvatns,ath,gagnasafn,geom",
    "vatnafar_punktar": "objectid,fitjuflokkur,teguppsprettu,fyrirbaeritengdyfirbordsvatni,ath,gagnasafn,geom",
}


def fetch(layer, start):
    query = urllib.parse.urlencode({
        "service": "WFS", "version": "2.0.0", "request": "GetFeature", "typeNames": layer,
        "outputFormat": "application/json", "srsName": "EPSG:3857", "sortBy": "objectid",
        "propertyName": LAYERS[layer], "count": PAGE, "startIndex": start,
    })
    return get(WFS + "?" + query, json.loads)


def get(url, decode):
    """One GET with a generic user agent, tried again after a pause; returns the bytes and what they decode to."""
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    for attempt in range(5):
        try:
            with urllib.request.urlopen(request, timeout=300) as response:
                body = response.read()
            return body, decode(body)
        except (OSError, ValueError):
            if attempt == 4:
                raise
            time.sleep(5 * (attempt + 1))


def download(cache):
    """One request at a time, with a pause between; each page is written whole or not at all."""
    cache.mkdir(parents=True, exist_ok=True)
    for layer in LAYERS:
        start, total = 0, 1
        while start < total:
            path = cache / f"{layer}-{start:07d}.json.gz"
            if path.exists():
                with gzip.open(path, "rb") as stored:
                    page = json.load(stored)
            else:
                body, page = fetch(layer, start)
                partial = path.with_suffix(".part")
                partial.write_bytes(gzip.compress(body, 6, mtime=0))
                os.replace(partial, path)
                print(f"{layer}: {start + len(page['features'])} of {page['numberMatched']}", flush=True)
                time.sleep(1)
            total = page["numberMatched"]
            if not page["features"]:
                raise ValueError(f"{layer}: empty page at {start} of {total}")
            start += len(page["features"])


def features(cache, layer):
    """Every cached feature of a layer, checked for the pinned release and for repeats."""
    seen, total = set(), None
    for path in sorted(cache.glob(f"{layer}-*.json.gz")):
        with gzip.open(path, "rb") as stored:
            page = json.load(stored)
        total = page["numberMatched"]
        for feature in page["features"]:
            properties = feature["properties"]
            if properties["gagnasafn"] != RELEASE:
                raise ValueError(f"{layer}: expected {RELEASE!r}, got {properties['gagnasafn']!r}")
            if properties["objectid"] in seen:
                raise ValueError(f"{layer}: objectid {properties['objectid']} came twice")
            seen.add(properties["objectid"])
            yield properties, feature["geometry"]
    if len(seen) != total:
        raise ValueError(f"{layer}: {len(seen)} features cached of {total}")


# Everything below works in Web Mercator metres, y north; the file stores z = -y.
RADIUS = 6378137.0
UNIT = 4  # Mercator metres per stored step: under 2 m on the ground in Iceland.
TOLERANCE = 5.0  # Ground metres a simplified line may stray from the mapped one.
WIDTH_TOLERANCE = 3.0  # Ground metres a stored width may differ from the measured one.
SPACING = 10.0  # Mercator metres between points along an area's banks.
TERRARIUM = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium"


def ground(y):
    """Ground metres per Mercator metre at northing y."""
    return 1 / math.cosh(y / RADIUS)


class Heights:
    """Terrain Tiles at zoom 11 (about 33 m a pixel in Iceland), cached like the map pages."""

    ZOOM = 11

    def __init__(self, cache):
        self.cache = cache / "terrarium"
        self.cache.mkdir(parents=True, exist_ok=True)
        self.tiles = collections.OrderedDict()

    def place(self, x, y):
        """Tile column and row of a position, with their fractions."""
        span = 2 * math.pi * RADIUS / (1 << self.ZOOM)
        return (x + math.pi * RADIUS) / span, (math.pi * RADIUS - y) / span

    def __call__(self, x, y):
        column, row = self.place(x, y)
        key = int(column), int(row)
        if key not in self.tiles:
            path = self.cache / f"{self.ZOOM}-{key[0]}-{key[1]}.png"
            if not path.exists():
                url = f"{TERRARIUM}/{self.ZOOM}/{key[0]}/{key[1]}.png"
                body, _ = get(url, lambda data: Image.open(io.BytesIO(data)).verify())
                partial = path.with_suffix(".part")
                partial.write_bytes(body)
                os.replace(partial, path)
                time.sleep(0.05)
            rgb = np.asarray(Image.open(io.BytesIO(path.read_bytes())).convert("RGB"), dtype=float)
            self.tiles[key] = rgb[:, :, 0] * 256 + rgb[:, :, 1] + rgb[:, :, 2] / 256 - 32768
            if len(self.tiles) > 64:
                self.tiles.popitem(last=False)
        return float(self.tiles[key][int((row - key[1]) * 256), int((column - key[0]) * 256)])


def read_map(cache, report):
    """River lines (first vertex upstream), river areas, lakes and falls."""
    lines, areas, lakes, falls = [], [], [], []
    kept = collections.Counter()
    for p, geometry in features(cache, "vatnafar_linur"):
        river = p["yfirbordsvatn"] == 1 and p["ahrifmanna"] != 3
        kept["linur", river, p["yfirbordsvatn"], p["ahrifmanna"], p["skurhlu"], p["adstodarlina"]] += 1
        if river:
            lines.extend(np.array(part, dtype=float) for part in geometry["coordinates"] if len(part) > 1)
    for p, geometry in features(cache, "vatnafar_flakar"):
        water = p["yfirbordsvatn"]
        river = p["fitjuflokkur"] == 701 and water == 1 and p["ahrifmanna"] != 3
        kept["flakar", river, p["fitjuflokkur"], water, p["ahrifmanna"]] += 1
        if river or water == 3:
            (areas if river else lakes).extend(
                shapely.Polygon(rings[0], rings[1:]) for rings in geometry["coordinates"])
    for p, geometry in features(cache, "vatnafar_punktar"):
        fall = p["fyrirbaeritengdyfirbordsvatni"] in (3, 4)
        kept["punktar", fall, p["fitjuflokkur"], p["teguppsprettu"], p["fyrirbaeritengdyfirbordsvatni"]] += 1
        if fall:
            falls.append((p["fyrirbaeritengdyfirbordsvatni"] == 4, *geometry["coordinates"]))
    for key, count in sorted(kept.items(), key=str):
        report(f"{'keep' if key[1] else 'drop'} {key[0]} {key[2:]}: {count}")
    return lines, areas, lakes, falls


def medial_graph(polygon):
    """The area's middle: Voronoi vertices of its banks that lie inside it, with their half-widths."""
    dense = shapely.segmentize(polygon, SPACING)
    sites = np.unique(shapely.get_coordinates(dense), axis=0)
    origin = sites[0].copy()
    voronoi = Voronoi(sites - origin)
    nodes = voronoi.vertices + origin
    shapely.prepare(polygon)
    inside = shapely.contains_xy(polygon, nodes[:, 0], nodes[:, 1])
    ridges = np.array(voronoi.ridge_vertices)
    usable = (ridges >= 0).all(axis=1)
    usable[usable] = inside[ridges[usable]].all(axis=1)
    edges, sides = ridges[usable], voronoi.ridge_points[usable]
    radius = np.full(len(nodes), np.inf)
    for end in (0, 1):
        radius[edges[:, end]] = np.linalg.norm(nodes[edges[:, end]] - sites[sides[:, 0]], axis=1)
    used, edges = np.unique(edges, return_inverse=True)
    return nodes[used], radius[used], edges.reshape(-1, 2)


def area_lines(polygon, contacts, lake_points, stats):
    """Centre lines of one river area, in no particular direction, as arrays of (x, y, ground width)."""
    nodes, radius, edges = medial_graph(polygon)
    if not len(edges):
        stats["areas with no centre line"] += 1
        return []
    scale = ground(polygon.centroid.y)
    length = np.linalg.norm(nodes[edges[:, 0]] - nodes[edges[:, 1]], axis=1)
    # A slight preference for the wider arm where a braided river offers two.
    cost = np.maximum(length, 1e-6) * (1 + 20 / (radius[edges].mean(axis=1) + 5))
    graph = coo_matrix((np.concatenate((cost, cost)), (
        np.concatenate((edges[:, 0], edges[:, 1])), np.concatenate((edges[:, 1], edges[:, 0])))),
        shape=(len(nodes), len(nodes))).tocsr()

    tree = cKDTree(nodes)
    ends = []  # (kind, node, joining point or None)
    for kind, point in contacts:
        ends.append((kind, int(tree.query(point)[1]), point))
    for point in lake_points:
        ends.append(("lake", int(tree.query(point)[1]), None))
    if not ends:
        seed = int(np.argmax(radius))
        reach = dijkstra(graph, indices=seed)
        ends.append(("tip", int(np.argmax(np.where(np.isfinite(reach), reach, -1))), None))

    # Add the far ends that no line or lake marks: river mouths and headwaters.
    for _ in range(12):
        reach = dijkstra(graph, indices=sorted({node for _, node, _ in ends}), min_only=True)
        reach = np.where(np.isfinite(reach), reach, -1)
        far = int(np.argmax(reach))
        outflows = any(kind == "out" for kind, _, _ in ends)
        need = 800 if outflows and len(ends) > 1 else 200
        if reach[far] <= 0 or reach[far] * scale < need and len(ends) > 1:
            break
        ends.append(("tip", far, None))

    # Every end walks the shortest way to one of them; a middle that fell into pieces gets one in each.
    pieces = connected_components(graph, directed=False)[1]
    roots = {}
    for kind, node, _ in sorted(ends, key=lambda end: end[0] != "out"):
        roots.setdefault(pieces[node], node)
    roots = set(roots.values())
    _, toward, _ = dijkstra(graph, indices=sorted(roots), min_only=True, return_predecessors=True)
    used = {}  # node -> next node toward the root
    for kind, node, _ in ends:
        while node not in used and toward[node] >= 0:
            used[node] = int(toward[node])
            node = int(toward[node])

    joins = {(node, tuple(point)) for _, node, point in ends if point is not None}
    above = collections.Counter(used.values())
    stops = {node for node in used if above[node] != 1} | {node for node, _ in joins} | roots
    widths = 2 * radius * scale
    paths = []
    for start in sorted(node for node in used if node in stops):
        path = [start]
        while path[-1] in used:
            path.append(used[path[-1]])
            if path[-1] in stops:
                break
        xy, width = nodes[path], widths[path].copy()
        # Banks close in at the mouth of an area, so the middle reads narrow there: hold the width.
        along = np.concatenate(([0], np.cumsum(np.linalg.norm(np.diff(xy, axis=0), axis=1)))) * scale
        for leaf, distance in ((above[start] == 0, along), (path[-1] not in used, along[-1] - along)):
            if leaf:
                held = distance <= np.median(width) / 2
                if held.any() and not held.all():
                    width[held] = width[~held][np.argmin(distance[~held])]
        paths.append(np.column_stack((xy, np.maximum(width, 1))))
    for node, point in sorted(joins):
        width = max(widths[node], 1)
        paths.append(np.array([[*point, width], [*nodes[node], width]]))
    return paths


def river_areas(lines, areas, lakes, report):
    components = shapely.get_parts(shapely.union_all(areas))
    components = sorted(components, key=lambda part: part.bounds)
    starts = shapely.STRtree(shapely.points([line[0] for line in lines]))
    finishes = shapely.STRtree(shapely.points([line[-1] for line in lines]))
    lake_tree = shapely.STRtree(lakes)
    stats, out = collections.Counter(), []
    for polygon in components:
        contacts = [("out", lines[i][0]) for i in sorted(starts.query(polygon, predicate="dwithin", distance=3))]
        contacts += [("in", lines[i][-1]) for i in sorted(finishes.query(polygon, predicate="dwithin", distance=3))]
        lake_points = []
        for i in sorted(lake_tree.query(polygon, predicate="dwithin", distance=1)):
            shared = polygon.boundary.intersection(lakes[i].buffer(2))
            if not shared.is_empty:
                lake_points.append(shared.representative_point().coords[0])
        out.extend(area_lines(polygon, contacts, lake_points, stats))
    report(f"river areas: {len(areas)} polygons in {len(components)} connected pieces; " +
           ", ".join(f"{name}: {count}" for name, count in sorted(stats.items())))
    return out


def key(point):
    return round(float(point[0]), 1), round(float(point[1]), 1)


def orient(paths, heights, report):
    """Turns every path to run downstream: toward the nearest outlet along the network.

    Heights only choose the outlets, so that noise on flat, braided ground cannot turn single arms round.
    """
    ids, points = {}, []
    ends = []
    for path in paths:
        pair = []
        for point in (path[0], path[-1]):
            node = ids.setdefault(key(point), len(points))
            if node == len(points):
                points.append((float(point[0]), float(point[1])))
            pair.append(node)
        ends.append(pair)
    height = [0.0] * len(points)
    tile = lambda i: tuple(int(v) for v in heights.place(*points[i]))
    for i in sorted(range(len(points)), key=lambda i: (tile(i), i)):
        height[i] = heights(*points[i])
    beside = [[] for _ in points]
    for path, (a, b) in zip(paths, ends):
        length = float(np.linalg.norm(np.diff(path[:, :2], axis=0), axis=1).sum())
        beside[a].append((b, length))
        beside[b].append((a, length))

    seen, outlets = [False] * len(points), []
    for start in range(len(points)):
        if seen[start]:
            continue
        seen[start], stack, component = True, [start], []
        while stack:
            node = stack.pop()
            component.append(node)
            for other, _ in beside[node]:
                if not seen[other]:
                    seen[other] = True
                    stack.append(other)
        lowest = min(component, key=lambda i: (height[i], i))
        outlets.append(lowest)
        outlets += [i for i in component if i != lowest and len(beside[i]) == 1 and height[i] < 2]
    report(f"network: {len(ends)} pieces, {len(points)} nodes, {len(outlets)} outlets")

    away = [math.inf] * len(points)
    for i in outlets:
        away[i] = 0.0
    queue = [(0.0, i) for i in sorted(outlets)]
    while queue:
        distance, node = heapq.heappop(queue)
        if distance > away[node]:
            continue
        for other, length in beside[node]:
            if distance + length < away[other]:
                away[other] = distance + length
                heapq.heappush(queue, (away[other], other))
    return [path if away[a] >= away[b] else path[::-1] for path, (a, b) in zip(paths, ends)]


def chain(paths):
    """Join paths end to start wherever exactly one arrives and exactly one leaves."""
    leaving, arriving = collections.defaultdict(list), collections.Counter()
    for i, path in enumerate(paths):
        leaving[key(path[0])].append(i)
        arriving[key(path[-1])] += 1
    following = {}
    for i, path in enumerate(paths):
        node = key(path[-1])
        if arriving[node] == 1 and len(leaving.get(node, ())) == 1 and leaving[node][0] != i:
            following[i] = leaving[node][0]
    continued = set(following.values())
    done, out = set(), []
    # Heads first; what is left over is rings.
    for i in [i for i in range(len(paths)) if i not in continued] + list(range(len(paths))):
        if i in done:
            continue
        parts = [paths[i]]
        done.add(i)
        while following.get(i) is not None and following[i] not in done:
            i = following[i]
            done.add(i)
            part = paths[i]
            # Where a measured and an unmeasured stretch meet, the shared vertex keeps the width.
            parts[-1] = parts[-1].copy()
            parts[-1][-1, 2] = parts[-1][-1, 2] or part[0, 2]
            parts.append(part[1:])
        out.append(np.vstack(parts))
    return out


def simplify(path):
    """Douglas-Peucker on the course and the width together."""
    scale = ground(path[0, 1])
    point = path * [scale / TOLERANCE, scale / TOLERANCE, 1 / WIDTH_TOLERANCE]
    keep = np.zeros(len(path), bool)
    keep[[0, -1]] = True
    # A width that starts or stops is a vertex of its own, so unknown stays unknown.
    changes = np.flatnonzero((path[1:, 2] > 0) != (path[:-1, 2] > 0))
    keep[changes] = keep[changes + 1] = True
    fixed = np.flatnonzero(keep)
    ranges = list(zip(fixed[:-1], fixed[1:]))
    while ranges:
        first, last = ranges.pop()
        if last - first < 2:
            continue
        line = point[last] - point[first]
        offset = point[first + 1:last] - point[first]
        length = line @ line
        t = np.clip(offset @ line / length, 0, 1) if length else np.zeros(len(offset))
        distance = ((offset - t[:, None] * line) ** 2).sum(axis=1)
        furthest = int(np.argmax(distance))
        if distance[furthest] > 1:
            split = first + 1 + furthest
            keep[split] = True
            ranges += [(first, split), (split, last)]
    return path[keep]


def number(out, value):
    while value >= 0x80:
        out.append(value & 0x7f | 0x80)
        value >>= 7
    out.append(value)


def signed(out, value):
    number(out, value << 1 if value >= 0 else (-value << 1) - 1)


def pack(paths, falls):
    records = []
    for path in paths:
        x = np.round(path[:, 0] / UNIT).astype(int)
        z = np.round(-path[:, 1] / UNIT).astype(int)
        width = np.where(path[:, 2] > 0, np.maximum(1, np.round(path[:, 2])), 0).astype(int)
        moved = np.concatenate(([True], (np.diff(x) != 0) | (np.diff(z) != 0)))
        if moved.sum() > 1:
            records.append((x[moved].tolist(), z[moved].tolist(), width[moved].tolist()))
    # Neighbours next to each other compress better; the order is part of the data's version.
    records.sort(key=lambda r: (r[1][0] >> 12, r[0][0] >> 12, r[1][0], r[0][0], r[1], r[0]))
    data = bytearray()
    last_x = last_z = 0
    for x, z, width in records:
        number(data, len(x))
        data.append(1 if any(width) else 0)
        signed(data, x[0] - last_x)
        signed(data, z[0] - last_z)
        last_x, last_z = x[0], z[0]
        for i in range(1, len(x)):
            signed(data, x[i] - x[i - 1])
            signed(data, z[i] - z[i - 1])
        if any(width):
            for i, value in enumerate(width):
                signed(data, value - (width[i - 1] if i else 0))
    points = sorted((round(-y / UNIT), round(x / UNIT), int(rapids)) for rapids, x, y in falls)
    last_x = last_z = 0
    for z, x, rapids in points:
        data.append(rapids)
        signed(data, x - last_x)
        signed(data, z - last_z)
        last_x, last_z = x, z
    header = struct.pack(">IIIIII", 0x49535256, 1, UNIT, len(records), sum(len(r[0]) for r in records), len(points))
    return header, bytes(data), records


def check_direction(name, lines, heights, report):
    """How often a line's first vertex is higher than its last, on a fixed sample of longer lines."""
    long = [line for line in lines
            if np.linalg.norm(np.diff(line[:, :2], axis=0), axis=1).sum() * ground(line[0, 1]) > 500]
    sample = random.Random(1).sample(long, min(2000, len(long)))
    falls = [heights(*line[0, :2]) - heights(*line[-1, :2]) for line in sample]
    down, up = sum(d > 3 for d in falls), sum(d < -3 for d in falls)
    report(f"{name}: {len(sample)} of {len(long)} paths over 500 m; {down} run downhill, {up} uphill "
           f"({sum(d < -20 for d in falls)} by over 20 m), {len(sample) - down - up} within 3 m; "
           f"{100 * down / (down + up):.1f}% of the decided ones run downhill")


def build(cache, output, report=print):
    heights = Heights(cache)
    lines, areas, lakes, falls = read_map(cache, report)
    check_direction("vertex order of the mapped lines", lines, heights, report)
    centres = river_areas(lines, areas, lakes, report)
    paths = [np.column_stack((line, np.zeros(len(line)))) for line in lines] + centres
    paths = orient(paths, heights, report)
    paths = chain(paths)
    check_direction("direction stored", paths, heights, report)
    paths = [simplify(path) for path in paths]
    header, data, records = pack(paths, falls)
    with output.open("wb") as raw, gzip.GzipFile(filename="", mode="wb", compresslevel=9, fileobj=raw, mtime=0) as out:
        out.write(header + data)
    report(f"wrote {output}: {len(records)} lines, {sum(len(r[0]) for r in records)} vertices, "
           f"{len(falls)} falls and rapids, {output.stat().st_size} bytes")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--cache", type=Path, default=Path.home() / ".cache/earth-platform-iceland-rivers")
    args = parser.parse_args()
    download(args.cache)
    build(args.cache, args.output)


if __name__ == "__main__":
    main()
