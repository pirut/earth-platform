#!/usr/bin/env python3
"""Download and pack Iceland's mapped rivers for the game.

Input: IS 50V Vatnafar 1:50,000, release 29.01.2025, Natural Science Institute of
Iceland (Natturufraedistofnun), CC BY 4.0.
https://gatt.natt.is/geonetwork/srv/api/records/83E61CBF-8498-4259-A40C-3B628EA34FB7
IS 50V Strandlina (coastline), release 23.11.2026, same institute and licence, only to
find where rivers reach the sea; none of it is stored.
https://gatt.natt.is/geonetwork/srv/api/records/FE3E66F8-7749-409A-8795-02207CE27613

Usage: iceland-rivers.py [--cache DIR] OUTPUT.bin.gz

Kept: river and stream lines, and river areas, turned into centre lines with the width
of the area; waterfall and rapids points. Dropped: ditches and canals, lakes, glaciers,
islands, man-made water, springs. Coordinates are rounded and lines simplified.

A river area gets one line down each arm that is wider than about 20 m. Not covered: arms
and backwaters narrower than that beside a wider line, and the fringes of an area outside
half the stored width of its lines. The build reports how much.

Pages and height tiles already in the cache are not downloaded again, so an interrupted
run resumes. The output depends only on the cached files (and the library versions).
Requires numpy 2.6, scipy 1.18, shapely 2.2 and pillow 13.

Flow direction: the map's vertex order is not reliably downstream (about six lines in ten
agree with the heights), and areas carry none. A direction is first proposed from the net,
then stored as known only where the heights bear it out:

1. The measured channels (river areas), joined by short mapped river lines from one area to
   the next, drain to where they reach the mapped coast; a part that does not, to a lake or
   glacier it touches; only a part with neither, to its lowest end. Mapped streams then hang
   on that net and are never the outlet of a measured river.
2. Heights are Copernicus DEM GLO-30, which the game also reads, and are not stored. It is a
   surface model, so a channel takes a low percentile across itself and a minimum along
   itself. The water is flooded up from the outlets over that surface.
3. A piece is known only if the water falls by FALL metres (STREAM_FALL for a stream) from
   1.5 km above it to 1.5 km below it along the proposed direction, the piece itself does not
   climb more than AGAINST metres (STREAM_AGAINST for a stream), the heights before cleaning
   do not rise there, and it is not a link between two channels that each fall on their own.
   Everything else (flat water, hollows, rising readings, braid links) is stored as unknown.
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
    "IS_50V:strandlina_linur": "objectid,fitjuflokkur,gagnasafn,geom",
}
# Layers that are not of the Vatnafar release, and pages smaller than PAGE.
RELEASES = {"IS_50V:strandlina_linur": "IS 50V, útgáfa 23.11.2026"}
PAGES = {"IS_50V:strandlina_linur": 500}


def fetch(layer, start):
    query = urllib.parse.urlencode({
        "service": "WFS", "version": "2.0.0", "request": "GetFeature", "typeNames": layer,
        "outputFormat": "application/json", "srsName": "EPSG:3857", "sortBy": "objectid",
        "propertyName": LAYERS[layer], "count": PAGES.get(layer, PAGE), "startIndex": start,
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
            path = cache / f"{layer.replace(':', '_')}-{start:07d}.json.gz"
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
    release = RELEASES.get(layer, RELEASE)
    for path in sorted(cache.glob(f"{layer.replace(':', '_')}-*.json.gz")):
        with gzip.open(path, "rb") as stored:
            page = json.load(stored)
        total = page["numberMatched"]
        for feature in page["features"]:
            properties = feature["properties"]
            if properties["gagnasafn"] != release:
                raise ValueError(f"{layer}: expected {release!r}, got {properties['gagnasafn']!r}")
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
COPERNICUS = "https://copernicus-dem-30m.s3.amazonaws.com"
ARM = 20.0  # Ground metres: a river arm this wide gets its own line.
SLACK = 10.0  # Metres a mapped line may rise on the way from one river area to the next.
BANK_WIDTH = 6.0  # Ground metres of width stored where a mapped stream meets an area's bank.
STEP = 100.0  # Ground metres: the longest stretch whose direction is decided in one piece.
ACROSS = 45.0  # Ground metres each side of a channel, at least, where its height is looked for.
LOW = 20  # The percentile of the heights across a channel that is taken for its water.
ALONG = 2  # Times each point of a channel takes the lowest of its neighbours' heights.
SMOOTH = 100  # Times the channel heights are averaged along the net.
FLAT = 0.2  # Metres: a difference of level below this does not decide a direction.
COASTAL = 30.0  # Ground metres from the coast within which a loose end is at the sea.
NECK = 150.0  # Ground metres across which the middle of one area is rejoined, through its water.
THIN = 15.0  # Ground metres: the cell in which one point stands for a piece of a middle when necks are sought.
NECK_WAYS = 8  # Ways tried between two pieces, shortest first, for one that stays in the water.
GAP = 1000.0  # Ground metres of mapped line that is always taken as part of the channel between two areas.
BRIDGE = 10_000.0  # Ground metres of mapped line that may join one river area to the next.
TREND = 1500.0  # Ground metres each way along the net over which the fall of the water is read.
AGAINST = 0.5  # Metres a measured piece itself may climb and still have a known direction.
FALL = 1.0  # Metres a measured channel must fall over that reach to have a known direction.
STREAM_FALL = 2.0  # The same for a mapped stream, whose height is one reading of the surface model.
STREAM_AGAINST = 2.0  # And what a stream piece may climb: that one reading is no better than this.
FLAT_FALL = 0.5  # Metres: below this a reach is reported as flat.
# Kilometres of measured line that may be stored as unknown. The build fails above it.
CEILING = 2100.0


def ground(y):
    """Ground metres per Mercator metre at northing y."""
    return 1 / math.cosh(y / RADIUS)


class Heights:
    """Copernicus DEM GLO-30, one file for each square degree, cached like the map pages; the sea is 0."""

    def __init__(self, cache):
        self.cache = cache / "glo30"
        self.cache.mkdir(parents=True, exist_ok=True)
        self.tiles = collections.OrderedDict()

    def tile(self, key):
        south, west = key
        name = f"Copernicus_DSM_COG_10_N{south:02d}_00_W{-west:03d}_00_DEM"
        path = self.cache / f"{name}.tif"
        if not path.exists():
            body, _ = get(f"{COPERNICUS}/{name}/{name}.tif", lambda data: Image.open(io.BytesIO(data)).verify())
            partial = path.with_suffix(".part")
            partial.write_bytes(body)
            os.replace(partial, path)
            time.sleep(0.2)
        return np.asarray(Image.open(path))

    def load(self, key):
        if key not in self.tiles:
            self.tiles[key] = self.tile(key)
            if len(self.tiles) > 8:
                self.tiles.popitem(last=False)
        self.tiles.move_to_end(key)
        return self.tiles[key]

    def many(self, x, y):
        """Heights at arrays of Web Mercator positions."""
        latitude = np.degrees(2 * np.arctan(np.exp(y / RADIUS)) - math.pi / 2)
        longitude = np.degrees(x / RADIUS)
        south, west = np.floor(latitude).astype(int), np.floor(longitude).astype(int)
        result = np.empty(len(x))
        for key in sorted(set(zip(south.tolist(), west.tolist()))):
            here = np.flatnonzero((south == key[0]) & (west == key[1]))
            tile = self.load(key)
            rows, columns = tile.shape
            row = np.minimum(rows - 1, ((key[0] + 1 - latitude[here]) * rows).astype(int))
            column = np.minimum(columns - 1, ((longitude[here] - key[1]) * columns).astype(int))
            result[here] = tile[row, column]
        return result

    @staticmethod
    def place(x, y):
        """Latitude and longitude of a Web Mercator position."""
        return math.degrees(2 * math.atan(math.exp(y / RADIUS)) - math.pi / 2), math.degrees(x / RADIUS)

    def __call__(self, x, y):
        latitude, longitude = self.place(x, y)
        key = math.floor(latitude), math.floor(longitude)
        tile = self.load(key)
        rows, columns = tile.shape
        row = min(rows - 1, int((key[0] + 1 - latitude) * rows))
        return float(tile[row, min(columns - 1, int((longitude - key[1]) * columns))])


class Near:
    """Whether positions lie within some ground metres of a set of mapped geometries."""

    def __init__(self, parts):
        self.parts = list(parts)
        self.tree = shapely.STRtree(self.parts)

    def __call__(self, x, y, metres):
        return len(self.tree.query(shapely.Point(x, y), predicate="dwithin", distance=metres / ground(y))) > 0

    def many(self, x, y, metres):
        """The same for arrays of positions and distances."""
        distance = np.asarray(metres) * np.cosh(y / RADIUS)
        hits = self.tree.query(shapely.points(x, y), predicate="dwithin", distance=distance)
        result = np.zeros(len(x), bool)
        result[hits[0]] = True
        return result


def read_coast(cache):
    segments = []
    for _, geometry in features(cache, "IS_50V:strandlina_linur"):
        parts = geometry["coordinates"]
        for part in parts if geometry["type"] == "MultiLineString" else [parts]:
            # Short runs of the coast, so that each search looks at little of it.
            segments.extend(shapely.LineString(part[i:i + 17]) for i in range(0, len(part) - 1, 16))
    return Near(segments)


def read_map(cache, report):
    """River lines (first vertex upstream), river areas, lakes and falls."""
    lines, areas, lakes, falls, ice = [], [], [], [], []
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
        if river or water in (3, 4):
            (areas if river else lakes if water == 3 else ice).extend(
                shapely.Polygon(rings[0], rings[1:]) for rings in geometry["coordinates"])
    for p, geometry in features(cache, "vatnafar_punktar"):
        fall = p["fyrirbaeritengdyfirbordsvatni"] in (3, 4)
        kept["punktar", fall, p["fitjuflokkur"], p["teguppsprettu"], p["fyrirbaeritengdyfirbordsvatni"]] += 1
        if fall:
            falls.append((p["fyrirbaeritengdyfirbordsvatni"] == 4, *geometry["coordinates"]))
    for key, count in sorted(kept.items(), key=str):
        report(f"{'keep' if key[1] else 'drop'} {key[0]} {key[2:]}: {count}")
    return lines, areas, lakes, falls, ice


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
    nodes, radius, edges = nodes[used], radius[used], edges.reshape(-1, 2)
    return nodes, radius, np.vstack((edges, necks(polygon, nodes, edges)))


def neck_candidates(nodes, piece, reach, cell):
    """For each two pieces of a middle that come within reach, the shortest few ways from one to the other.

    One node stands for its piece in each cell, and the neighbours are looked up a few at a time: all pairs of
    nodes within reach in a large area would not fit in memory.
    """
    squares = np.floor(nodes / cell).astype(np.int64)
    _, keep = np.unique(np.column_stack((piece, squares)), axis=0, return_index=True)
    keep = np.sort(keep)
    tree = cKDTree(nodes[keep])
    best = {}
    for start in range(0, len(keep), 500):
        chunk = keep[start:start + 500]
        found = tree.query_ball_point(nodes[chunk], reach)
        a = np.repeat(chunk, [len(others) for others in found])
        b = keep[np.fromiter((i for others in found for i in others), np.int64, len(a))]
        other = piece[a] < piece[b]
        a, b = a[other], b[other]
        lengths = np.linalg.norm(nodes[a] - nodes[b], axis=1)
        order = np.lexsort((b, a, lengths, piece[b], piece[a]))
        a, b, lengths = a[order], b[order], lengths[order]
        both = np.column_stack((piece[a], piece[b]))
        first = np.flatnonzero(np.concatenate(([True], (both[1:] != both[:-1]).any(axis=1)))) if len(a) else []
        for i, j in zip(first, [*first[1:], len(a)]):
            ways = best.setdefault((int(both[i, 0]), int(both[i, 1])), [])
            ways += [(float(lengths[k]), int(a[k]), int(b[k])) for k in range(i, min(j, i + NECK_WAYS))]
            ways.sort()
            del ways[NECK_WAYS:]
    return [(a, b) for _, a, b in sorted(way for ways in best.values() for way in ways)]


def necks(polygon, nodes, edges):
    """Edges that rejoin a middle broken where its area is too narrow to hold a point of it."""
    if not len(edges):
        return edges
    matrix = coo_matrix((np.ones(len(edges)), (edges[:, 0], edges[:, 1])), shape=(len(nodes), len(nodes)))
    count, piece = connected_components(matrix, directed=False)
    if count == 1:
        return edges[:0]
    metre = ground(polygon.centroid.y)
    pairs = neck_candidates(nodes, piece, NECK / metre, THIN / metre)
    water = shapely.buffer(polygon, 2 / metre)
    shapely.prepare(water)
    joined, added = Sets(count), []
    for a, b in pairs:
        if joined(piece[a]) != joined(piece[b]) and water.covers(shapely.LineString((nodes[a], nodes[b]))):
            joined.join(piece[a], piece[b])
            added.append((a, b))
    return np.array(added, dtype=edges.dtype).reshape(-1, 2)


def add_arms(nodes, radius, edges, graph, scale, chosen, stats):
    """Adds to the chosen edges (pairs of nodes) a line down each wide arm that they miss."""
    wide = 2 * radius * scale >= ARM
    tree = cKDTree(nodes)
    covered = np.zeros(len(nodes), bool)

    def cover(found):
        found = [i for i in found if not covered[i]]
        for hits in tree.query_ball_point(nodes[found], np.maximum(radius[found], 1)) if found else []:
            covered[hits] = True

    spine = {node for edge in chosen for node in edge}
    cover(sorted(spine))

    # Every loop round an island is in what is left of the wide middle once its blind spurs are cut off.
    beside = collections.defaultdict(set)
    for a, b in edges:
        if wide[a] and wide[b]:
            beside[int(a)].add(int(b))
            beside[int(b)].add(int(a))
    for a, b in chosen:
        beside[a].add(b)
        beside[b].add(a)
    leaves = [node for node, others in beside.items() if len(others) < 2 and node not in spine]
    while leaves:
        node = leaves.pop()
        for other in beside.pop(node, ()):
            beside[other].discard(node)
            if len(beside[other]) == 1 and other not in spine:
                leaves.append(other)

    # Its runs between junctions, longest uncovered first.
    taken, runs = set(chosen), []
    junction = lambda node: len(beside[node]) != 2 or node in spine
    done = set()
    for start in sorted(node for node in beside if junction(node)):
        for step in sorted(beside[start]):
            run = [start, step]
            if frozenset(run) in done:
                continue
            while not junction(run[-1]) and run[-1] != start:
                run.append(next(other for other in sorted(beside[run[-1]]) if other != run[-2]))
            done.update(frozenset(pair) for pair in zip(run, run[1:]))
            runs.append(run)
    away, toward, _ = dijkstra(graph, indices=sorted(spine), min_only=True, return_predecessors=True)

    def missing(run):
        open_ = [i for i in run if not covered[i]]
        return len(open_) * SPACING * scale / 2

    def take(run):
        for a, b in zip(run, run[1:]):
            taken.add((a, b) if a < b else (b, a))
        cover(run)
        # Down to the spine, so that the arm joins the river.
        for end in (run[0], run[-1]):
            node = end
            while node not in spine and toward[node] >= 0:
                following = int(toward[node])
                taken.add((node, following) if node < following else (following, node))
                node = following

    for run in sorted(runs, key=lambda run: (-missing(run), run)):
        if missing(run) >= ARM:
            stats["arms round islands"] += 1
            take(run)

    # Wide blind arms: from the far end of each, the shortest way back.
    for _ in range(400):
        open_ = np.flatnonzero(wide & ~covered & np.isfinite(away))
        if not len(open_):
            break
        far = int(open_[np.argmax(away[open_])])
        if away[far] * scale < max(60.0, 2 * radius[far] * scale):
            covered[far] = True
            continue
        run = [far]
        while run[-1] not in spine and toward[run[-1]] >= 0:
            run.append(int(toward[run[-1]]))
        stats["blind arms"] += 1
        take(run)
    return taken


def mouth_points(polygon, coast):
    """Where an area opens onto the sea: the middle of each stretch of its bank that lies on the coast."""
    metre = ground(polygon.centroid.y)
    near = coast.tree.query(polygon, predicate="dwithin", distance=10 / metre)
    if not len(near):
        return []
    shared = polygon.boundary.intersection(shapely.buffer(shapely.union_all([coast.parts[i] for i in near]), 8 / metre))
    parts = shapely.get_parts(shapely.line_merge(shared) if shared.geom_type == "MultiLineString" else shared)
    return [(part.interpolate(0.5, normalized=True).coords[0], part.length * metre)
            for part in parts if part.length * metre > 8]


def area_lines(polygon, contacts, lake_points, coast, stats, mouths):
    """Centre lines of one river area, in no particular direction, as arrays of (x, y, ground width).

    Adds to mouths the points where they reach the sea."""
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
    open_bank = {}
    for point, stretch in mouth_points(polygon, coast):
        node = int(tree.query(point)[1])
        ends.append(("out", node, point))
        open_bank[point] = stretch
        mouths.add(key(point))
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
    chosen = set()
    for kind, node, _ in ends:
        while toward[node] >= 0:
            following = int(toward[node])
            chosen.add((node, following) if node < following else (following, node))
            node = following
    chosen = add_arms(nodes, radius, edges, graph, scale, chosen, stats)

    beside = collections.defaultdict(list)
    for a, b in sorted(chosen):
        beside[a].append(b)
        beside[b].append(a)
    joins = {(node, tuple(point)) for _, node, point in ends if point is not None}
    stops = {node for node in beside if len(beside[node]) != 2} | {node for node, _ in joins if node in beside}
    widths = 2 * radius * scale
    paths, done = [], set()
    for start in sorted(stops) + sorted(beside):  # The second half finds rings without a junction.
        for step in beside[start]:
            path = [start, step]
            if frozenset(path) in done:
                continue
            while path[-1] not in stops and path[-1] != start:
                path.append(next(other for other in beside[path[-1]] if other != path[-2]))
            done.update(frozenset(pair) for pair in zip(path, path[1:]))
            xy, width = nodes[path], widths[path].copy()
            # Banks close in at a sea mouth, so the middle reads narrow there: hold the width.
            along = np.concatenate(([0], np.cumsum(np.linalg.norm(np.diff(xy, axis=0), axis=1)))) * scale
            for end, distance in ((start, along), (path[-1], along[-1] - along)):
                if len(beside[end]) == 1 and coast(*nodes[end], widths[end] / 2 + 60):
                    held = distance <= np.median(width) / 2
                    if held.any() and not held.all():
                        width[held] = width[~held][np.argmin(distance[~held])]
            paths.append(np.column_stack((xy, np.maximum(width, 1))))
    for node, point in sorted(joins):
        # Narrow at the bank, so that nothing outside the area gets wet, nor a side stream wide.
        width = max(widths[node], 1)
        at_bank = min(width, open_bank[point]) if point in open_bank else min(width, BANK_WIDTH)
        paths.append(np.array([[*point, at_bank], [*nodes[node], width]]))
    return paths


def river_areas(lines, areas, lakes, coast, mouths, report):
    components = shapely.get_parts(shapely.union_all(areas))
    components = sorted(components, key=lambda part: part.bounds)
    starts = shapely.STRtree(shapely.points([line[0] for line in lines]))
    finishes = shapely.STRtree(shapely.points([line[-1] for line in lines]))
    lake_tree = shapely.STRtree(lakes)
    stats, out = collections.Counter(), []
    for number_, polygon in enumerate(components):
        if number_ % 50 == 0:
            print(f"river areas: {number_} of {len(components)}", flush=True)
        contacts = [("out", lines[i][0]) for i in sorted(starts.query(polygon, predicate="dwithin", distance=3))]
        contacts += [("in", lines[i][-1]) for i in sorted(finishes.query(polygon, predicate="dwithin", distance=3))]
        lake_points = []
        for i in sorted(lake_tree.query(polygon, predicate="dwithin", distance=1)):
            shared = polygon.boundary.intersection(lakes[i].buffer(2))
            if not shared.is_empty:
                lake_points.append(shared.representative_point().coords[0])
        out.extend(area_lines(polygon, contacts, lake_points, coast, stats, mouths))
    report(f"river areas: {len(areas)} polygons in {len(components)} connected pieces; " +
           ", ".join(f"{name}: {count}" for name, count in sorted(stats.items())))
    return out


def key(point):
    return round(float(point[0]), 1), round(float(point[1]), 1)


def network(paths):
    """Nodes (path ends that meet), and for each path its two."""
    ids, points, ends = {}, [], []
    for path in paths:
        pair = []
        for point in (path[0], path[-1]):
            node = ids.setdefault(key(point), len(points))
            if node == len(points):
                points.append((float(point[0]), float(point[1])))
            pair.append(node)
        ends.append(pair)
    return points, ends


def length_of(path):
    return float(np.linalg.norm(np.diff(path[:, :2], axis=0), axis=1).sum()) * ground(path[0, 1])


def split(paths):
    """Cuts every path into pieces no longer than STEP."""
    out = []
    for path in paths:
        along = np.concatenate(([0], np.cumsum(np.linalg.norm(np.diff(path[:, :2], axis=0), axis=1))))
        count = int(math.ceil(along[-1] * ground(path[0, 1]) / STEP))
        if count < 2:
            out.append(path)
            continue
        cuts = along[-1] * np.arange(1, count) / count
        added = np.column_stack([np.interp(cuts, along, path[:, i]) for i in range(3)])
        order = np.argsort(np.concatenate((along, cuts)), kind="stable")
        whole = np.vstack((path, added))[order]
        marks = [0, *np.flatnonzero(order >= len(path)).tolist(), len(whole) - 1]
        out.extend(whole[a:b + 1] for a, b in zip(marks, marks[1:]))
    return out


def water_levels(paths, points, ends, heights):
    """The height of each node; on a measured channel, of its water rather than of what stands over it."""
    xy = np.array(points)
    level = np.maximum(heights.many(xy[:, 0], xy[:, 1]), 0)
    at, sx, sy = [], [], []
    for path, pair in zip(paths, ends):
        if path[:, 2].max() <= 0:
            continue
        for node, point, other in ((pair[0], path[0], path[1]), (pair[1], path[-1], path[-2])):
            dx, dy = other[0] - point[0], other[1] - point[1]
            size = math.hypot(dx, dy) or 1.0
            metre = ground(point[1])
            half = max(point[2] / 2, ACROSS)
            offsets = np.linspace(-half, half, min(41, max(7, int(2 * half / 15) + 1))) / metre
            sx.append(point[0] - dy / size * offsets)
            sy.append(point[1] + dx / size * offsets)
            at.append(np.full(len(offsets), node))
    at, sampled = np.concatenate(at), heights.many(np.concatenate(sx), np.concatenate(sy))
    order = np.lexsort((sampled, at))
    at, sampled = at[order], sampled[order]
    nodes, first, count = np.unique(at, return_index=True, return_counts=True)
    level[nodes] = np.maximum(sampled[first + (count - 1) * LOW // 100], 0)
    pairs = np.array([pair for path, pair in zip(paths, ends) if path[:, 2].max() > 0])
    for _ in range(ALONG):
        lowest = level.copy()
        np.minimum.at(lowest, pairs[:, 0], level[pairs[:, 1]])
        np.minimum.at(lowest, pairs[:, 1], level[pairs[:, 0]])
        level = lowest
    return level


class Sets:
    def __init__(self, count):
        self.parent = list(range(count))

    def __call__(self, i):
        while self.parent[i] != i:
            self.parent[i] = self.parent[self.parent[i]]
            i = self.parent[i]
        return i

    def join(self, a, b):
        self.parent[self(a)] = self(b)


def flood(beside, level, keys, starts):
    """Raises the water from the started nodes: a node's key is (level it must be filled to, metres of line)."""
    queue = [(*keys[i], i) for i in starts]
    heapq.heapify(queue)
    done = set()
    while queue:
        filled, distance, node = heapq.heappop(queue)
        if node in done or (filled, distance) > keys[node]:
            continue
        done.add(node)
        for other, length, _ in beside[node]:
            candidate = (max(filled, math.floor(level[other] / FLAT) * FLAT), distance + length)
            if other not in done and candidate < keys[other]:
                keys[other] = candidate
                heapq.heappush(queue, (*candidate, other))


class Net:
    """The directed network: pieces that run from their first point to their last."""


def orient(paths, heights, coast, still, mouths, report):
    paths = split(paths)
    points, ends = network(paths)
    count = len(points)
    xy = np.array(points)
    pairs = np.array(ends)
    length = [length_of(path) for path in paths]
    width = np.array([path[:, 2].max() for path in paths])
    measured_piece = width > 0
    level = water_levels(paths, points, ends, heights)
    degree = np.bincount(pairs.ravel(), minlength=count)
    node_width = np.zeros(count)
    for end in (0, 1):
        np.maximum.at(node_width, pairs[:, end], width)
    measured_degree = np.bincount(pairs[measured_piece].ravel(), minlength=count)
    coastal = np.array([key(point) in mouths for point in points])
    coastal |= (degree == 1) & coast.many(xy[:, 0], xy[:, 1], np.full(count, COASTAL))
    resting = still.many(xy[:, 0], xy[:, 1], node_width / 2 + 30)

    sets = Sets(count)
    for a, b in pairs[measured_piece]:
        sets.join(a, b)
    label = [sets(i) if measured_degree[i] else -1 for i in range(count)]
    wet = {label[i] for i in np.flatnonzero(coastal) if label[i] >= 0}

    # Mapped lines that join one part of the measured net to another, where one of them has no way to the sea.
    plain = [[] for _ in range(count)]
    for i, (a, b) in enumerate(ends):
        if not measured_piece[i]:
            plain[a].append((b, length[i], i))
            plain[b].append((a, length[i], i))
    reach, owner, back = [math.inf] * count, [i if label[i] >= 0 else -1 for i in range(count)], [None] * count
    queue = [(0.0, i) for i in range(count) if label[i] >= 0]
    for _, i in queue:
        reach[i] = 0.0
    heapq.heapify(queue)
    while queue:
        distance, node = heapq.heappop(queue)
        if distance > reach[node]:
            continue
        for other, step, i in plain[node]:
            if label[other] < 0 and distance + step < min(reach[other], BRIDGE):
                reach[other], owner[other], back[other] = distance + step, owner[node], (node, i)
                heapq.heappush(queue, (distance + step, other))
    meetings = sorted((reach[a] + length[i] + reach[b], i) for i, (a, b) in enumerate(ends)
                      if not measured_piece[i] and owner[a] >= 0 and owner[b] >= 0 and owner[a] != owner[b])
    main = measured_piece.copy()
    joined = Sets(count)
    seaward = {i: i in wet for i in set(label) if i >= 0}
    bridges = 0
    for total, i in meetings:
        a, b = ends[i]
        first, second = joined(label[owner[a]]), joined(label[owner[b]])
        if total > GAP and (total > BRIDGE or first == second or seaward[first] and seaward[second]):
            continue
        way, top, roots = [i], -math.inf, []
        for node in (a, b):
            while back[node] is not None:
                top = max(top, level[node])
                way.append(back[node][1])
                node = back[node][0]
            roots.append(level[node])
        if top > max(roots) + SLACK:  # Over a divide.
            continue
        main[way] = True
        if first != second:
            joined.join(first, second)
            seaward[joined(first)] = seaward[first] or seaward[second]
        bridges += 1

    beside = [[] for _ in range(count)]
    for i, (a, b) in enumerate(ends):
        if main[i] and a != b:
            beside[a].append((b, length[i], i))
            beside[b].append((a, length[i], i))
    parts = collections.defaultdict(list)
    whole = Sets(count)
    for a, b in pairs[main]:
        whole.join(a, b)
    for i in range(count):
        if beside[i]:
            parts[whole(i)].append(i)

    drains, landlocked, kinds = [], set(), collections.Counter()
    for part in parts.values():
        sea = [i for i in part if coastal[i]]
        lake = [i for i in part if resting[i]]
        bottom = min(level[i] for i in part)
        lake = [i for i in lake if level[i] <= bottom + SLACK]
        if sea:
            drains += sea
            kinds["drain to the sea"] += 1
        elif lake:
            lowest = min(level[i] for i in lake)
            drains += [i for i in lake if level[i] <= lowest + 3]
            kinds["drain to a lake or glacier"] += 1
        else:
            drains.append(min((i for i in part if len(beside[i]) == 1), key=lambda i: (level[i], i),
                              default=min(part, key=lambda i: (level[i], i))))
            landlocked.update(part)
            kinds["end on land"] += 1
    report(f"measured net: {int(measured_piece.sum())} pieces, {bridges} bridges of mapped line; " +
           ", ".join(f"{number_} parts {name}" for name, number_ in sorted(kinds.items())))

    # The water surface along the net: the channel heights averaged with their neighbours.
    a, b = pairs[main & (pairs[:, 0] != pairs[:, 1])].T
    matrix = coo_matrix((np.ones(2 * len(a)), (np.concatenate((a, b)), np.concatenate((b, a)))),
                        shape=(count, count)).tocsr()
    around = np.asarray(matrix.sum(axis=1)).ravel()
    inside = around > 0
    surface = level.copy()
    drains = sorted(set(drains))
    for _ in range(SMOOTH):
        surface[inside] = 0.5 * surface[inside] + 0.5 * (matrix @ surface)[inside] / around[inside]
        surface[drains] = level[drains]

    keys = [(math.inf, math.inf)] * count
    for i in drains:
        keys[i] = (math.floor(surface[i] / FLAT) * FLAT, 0.0)
    flood(beside, surface, keys, drains)

    # The streams, which drain into the net, the sea or a lake.
    streams = [[] for _ in range(count)]
    for i, (a, b) in enumerate(ends):
        if not main[i] and a != b:
            streams[a].append((b, length[i], i))
            streams[b].append((a, length[i], i))
    on_net = [i for i in range(count) if beside[i] and streams[i]]
    own = [i for i in range(count) if streams[i] and not beside[i] and (coastal[i] or resting[i] and degree[i] == 1)]
    for i in own:
        keys[i] = (math.floor(level[i] / FLAT) * FLAT, 0.0)
    fixed = [[(other, step, i) for other, step, i in streams[node] if not beside[other]] for node in range(count)]
    flood(fixed, level, keys, on_net + own)
    lost = [i for i in range(count) if streams[i] and keys[i][0] == math.inf]
    for i in sorted(lost, key=lambda i: (len(streams[i]) != 1, level[i], i)):
        if keys[i][0] == math.inf:
            keys[i] = (math.floor(level[i] / FLAT) * FLAT, 0.0)
            flood(fixed, level, keys, [i])

    net = Net()
    net.paths = []
    for i, (path, (a, b)) in enumerate(zip(paths, ends)):
        forward = (*keys[a], a) > (*keys[b], b)
        net.paths.append(path if forward else path[::-1])
        if not forward:
            ends[i] = [b, a]
    net.points, net.ends, net.length, net.width = points, ends, length, width
    net.level, net.keys, net.unknown = level, keys, np.zeros(len(paths), bool)
    net.raw = np.maximum(heights.many(xy[:, 0], xy[:, 1]), 0)
    net.coastal, net.resting, net.main, net.landlocked = coastal, resting, main, landlocked
    return net


def walk(net, node, edges, end, without):
    """The node some TREND along the net from here, taking the widest way at each fork."""
    travelled = 0.0
    while travelled < TREND:
        ways = [i for i in edges[node] if i != without]
        if not ways:
            break
        i = max(ways, key=lambda i: (net.width[i], -i))
        travelled += net.length[i]
        node = net.ends[i][end]
    return node


def judge(net, report):
    """Stores as unknown every piece whose proposed direction the heights do not bear out, and counts them.

    Raises ValueError where more measured line than CEILING is unknown, so that a change that loses
    directions shows.
    """
    count, ends = len(net.points), net.ends
    out, into = [[] for _ in range(count)], [[] for _ in range(count)]
    for i, (a, b) in enumerate(ends):
        if a != b:
            out[a].append(i)
            into[b].append(i)
    # From the drains up: what each node can reach.
    sea, lake = [False] * count, [False] * count
    for node in sorted(range(count), key=lambda i: (*net.keys[i], i)):
        if not out[node]:
            sea[node], lake[node] = bool(net.coastal[node]), bool(net.resting[node])
        for i in out[node]:
            sea[node] |= sea[ends[i][1]]
            lake[node] |= lake[ends[i][1]]
    drains, figures, check = collections.Counter(), collections.Counter(), collections.Counter()
    for i, (a, b) in enumerate(ends):
        measured_ = net.width[i] > 0
        need = FALL if measured_ else STREAM_FALL
        high, low = walk(net, a, into, 0, i), walk(net, b, out, 1, i)
        fall = net.level[high] - net.level[low]
        # A link between two channels: the other way round would fall just as well.
        link = (any(j != i for j in out[a]) and any(j != i for j in into[b])
                and net.level[walk(net, b, into, 0, i)] - net.level[walk(net, a, out, 1, i)] >= need)
        # The same reach read again from the surface model as it is, without cleaning.
        raw = net.raw[high] - net.raw[low]
        if fall <= -FLAT_FALL or net.level[b] - net.level[a] > (AGAINST if measured_ else STREAM_AGAINST):
            why = "the proposed direction runs uphill"
        elif fall < FLAT_FALL:
            why = f"flat, under {FLAT_FALL} m of fall in 3 km"
        elif fall < need:
            why = "too little fall to be sure"
        elif link:
            why = "a link between two channels"
        elif raw <= -FLAT_FALL:
            why = "the uncleaned heights disagree"
        else:
            why = "known"
        net.unknown[i] = why != "known"
        kind = "measured" if measured_ else "stream"
        figures[kind, why] += net.length[i] / 1000
        if measured_:
            drains["sea" if sea[b] else "a lake or glacier" if lake[b] else "land"] += net.length[i] / 1000
        if why == "known":
            check[kind, "fall" if raw >= FLAT_FALL else f"are flat, within {FLAT_FALL} m"] += net.length[i] / 1000
    report("measured line by where its water is led: " +
           ", ".join(f"{value:.0f} km {name}" for name, value in sorted(drains.items())))
    for (kind, why), value in sorted(figures.items()):
        report(f"direction, {kind}: {value:.0f} km {why}")
    for (kind, what), value in sorted(check.items()):
        report(f"known {kind} lines against the uncleaned heights: {value:.0f} km {what}")
    total = sum(value for (kind, why), value in figures.items() if kind == "measured" and why != "known")
    if total > CEILING:
        raise ValueError(f"{total:.0f} km of measured line has no known direction, {CEILING} allowed")


def disc_cover(paths, areas, water, report):
    """How much the measured lines, as wide as stored, wet outside their areas, and how much of them they miss."""
    pieces = []
    for path in paths:
        for a, b in zip(path, path[1:]):
            if a[2] <= 0 and b[2] <= 0:
                continue
            u, v = a[2] or b[2], b[2] or a[2]
            steps = max(1, int(np.hypot(*(b[:2] - a[:2])) * ground(a[1]) / 40))
            for i in range(steps):
                pair = [a[:2] + (b[:2] - a[:2]) * t for t in (i / steps, (i + 1) / steps)]
                radii = [(u + (v - u) * t) / 2 / ground(a[1]) for t in (i / steps, (i + 1) / steps)]
                discs = [shapely.buffer(shapely.Point(p), r, quad_segs=4) for p, r in zip(pair, radii)]
                pieces.append(shapely.convex_hull(shapely.union(*discs)))
    # In batches of neighbours: one union of everything at once takes gigabytes.
    pieces.sort(key=lambda piece: (round(piece.bounds[1] / 20_000), piece.bounds[0]))
    batches = [shapely.union_all(pieces[i:i + 5000]) for i in range(0, len(pieces), 5000)]
    del pieces
    wet = shapely.union_all(batches)
    del batches
    mapped = shapely.union_all(areas)
    metre = ground(shapely.centroid(mapped).y)
    square = metre ** 2 / 1e6
    missed = shapely.difference(mapped, wet)
    broad = missed.buffer(-ARM / 2 / metre).buffer(ARM / 2 / metre)
    spill = shapely.difference(wet, shapely.union_all([mapped, *water]))
    report(f"measured lines: {mapped.area * square:.0f} km2 of river area, {missed.area * square:.0f} km2 outside every "
           f"line's width ({broad.area * square:.1f} km2 of it in parts over {ARM:.0f} m wide); "
           f"{spill.area * square:.2f} km2 wet outside the mapped water, "
           f"{spill.buffer(-5 / metre).buffer(5 / metre).area * square:.2f} km2 of it in patches over 10 m across")
    return spill


def chain(paths, unknown):
    """Join paths end to start wherever exactly one arrives and exactly one leaves."""
    leaving, arriving = collections.defaultdict(list), collections.Counter()
    for i, path in enumerate(paths):
        leaving[key(path[0])].append(i)
        arriving[key(path[-1])] += 1
    following = {}
    for i, path in enumerate(paths):
        node = key(path[-1])
        if arriving[node] == 1 and len(leaving.get(node, ())) == 1:
            next_ = leaving[node][0]
            if next_ != i and unknown[next_] == unknown[i]:
                following[i] = next_
    continued = set(following.values())
    done, out, flags = set(), [], []
    # Heads first; what is left over is rings.
    for i in [i for i in range(len(paths)) if i not in continued] + list(range(len(paths))):
        if i in done:
            continue
        parts = [paths[i]]
        flags.append(bool(unknown[i]))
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
    return out, flags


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


def pack(paths, unknown, falls):
    records = []
    for path, unsure in zip(paths, unknown):
        x = np.round(path[:, 0] / UNIT).astype(int)
        z = np.round(-path[:, 1] / UNIT).astype(int)
        width = np.where(path[:, 2] > 0, np.maximum(1, np.round(path[:, 2])), 0).astype(int)
        moved = np.concatenate(([True], (np.diff(x) != 0) | (np.diff(z) != 0)))
        if moved.sum() > 1:
            records.append((x[moved].tolist(), z[moved].tolist(), width[moved].tolist(), int(unsure)))
    # Neighbours next to each other compress better; the order is part of the data's version.
    records.sort(key=lambda r: (r[1][0] >> 12, r[0][0] >> 12, r[1][0], r[0][0], r[1], r[0], r[3]))
    data = bytearray()
    last_x = last_z = 0
    for x, z, width, unsure in records:
        number(data, len(x))
        data.append((1 if any(width) else 0) | (2 if unsure else 0))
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
    lines, areas, lakes, falls, ice = read_map(cache, report)
    coast = read_coast(cache)
    check_direction("vertex order of the mapped lines", lines, heights, report)
    mouths = set()
    centres = river_areas(lines, areas, lakes, coast, mouths, report)
    paths = [np.column_stack((line, np.zeros(len(line)))) for line in lines] + centres
    still = Near(shapely.get_parts(shapely.boundary(lakes + ice)).tolist() + lakes + ice)
    del lines, centres
    net = orient(paths, heights, coast, still, mouths, report)
    del paths, coast, still
    judge(net, report)
    paths, unknown = chain(net.paths, net.unknown)
    del net
    check_direction("direction stored", paths, heights, report)
    report(f"direction unknown: {sum(length_of(p) for p, u in zip(paths, unknown) if u) / 1000:.0f} km of line, "
           f"{sum(length_of(p) for p, u in zip(paths, unknown) if u and p[:, 2].max() > 0) / 1000:.0f} km of it measured")
    paths = [simplify(path) for path in paths]
    disc_cover(paths, areas, lakes, report)
    header, data, records = pack(paths, unknown, falls)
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
