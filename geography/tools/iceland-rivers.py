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
agree with the heights), and areas carry none. So the direction comes from the network.
Each connected set of rivers drains to where it reaches the mapped coast; one that does
not drains to its lowest loose end. Every piece points toward the nearest such outlet
along the network, where going upstream onto lower ground costs extra, so a line over a
divide turns at the divide. Heights are Copernicus DEM GLO-30, which the game also reads;
none is stored. The build fails if a measured river ends nowhere, or a line climbs more
than 30 m, outside the listed exceptions.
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
SLACK = 10.0  # Metres of height difference taken for noise when working out the direction.
CLIMB_STEPS = 1  # How many SLACKs of climb it takes before a second inland end drains part of a set.
MOUTH = 400.0  # Ground metres a river line may stop short of the coast and still have reached the sea.
BANK_WIDTH = 6.0  # Ground metres of width stored where a mapped stream meets an area's bank.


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

    @staticmethod
    def place(x, y):
        """Latitude and longitude of a Web Mercator position."""
        return math.degrees(2 * math.atan(math.exp(y / RADIUS)) - math.pi / 2), math.degrees(x / RADIUS)

    def __call__(self, x, y):
        latitude, longitude = self.place(x, y)
        key = math.floor(latitude), math.floor(longitude)
        if key not in self.tiles:
            self.tiles[key] = self.tile(key)
            if len(self.tiles) > 8:
                self.tiles.popitem(last=False)
        self.tiles.move_to_end(key)
        tile = self.tiles[key]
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
    return nodes[used], radius[used], edges.reshape(-1, 2)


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


def area_lines(polygon, contacts, lake_points, coast, stats):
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
        paths.append(np.array([[*point, min(width, BANK_WIDTH)], [*nodes[node], width]]))
    return paths


def river_areas(lines, areas, lakes, coast, report):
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
        out.extend(area_lines(polygon, contacts, lake_points, coast, stats))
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


def levels(points, heights):
    result = [0.0] * len(points)
    tile = lambda i: tuple(math.floor(v) for v in heights.place(*points[i]))
    for i in sorted(range(len(points)), key=lambda i: (tile(i), i)):
        result[i] = heights(*points[i])
    return result


def length_of(path):
    return float(np.linalg.norm(np.diff(path[:, :2], axis=0), axis=1).sum()) * ground(path[0, 1])


def measured(paths):
    """The greatest width at each path end, from the last hundred metres of the paths that meet there."""
    widest = collections.defaultdict(float)
    for path in paths:
        for part in (path, path[::-1]):
            along = np.concatenate(([0], np.cumsum(np.linalg.norm(np.diff(part[:, :2], axis=0), axis=1))))
            node = key(part[0])
            widest[node] = max(widest[node], float(part[along * ground(part[0, 1]) <= 100, 2].max()))
    return widest


def at_sea(coast, point, width, loose):
    """Whether a node is where a river meets the mapped coast; a loose end may stop a little short of it."""
    return coast(*point, width / 2 + (MOUTH if loose else 60))


def orient(paths, heights, coast, still, report):
    """Turns every path to run downstream.

    The network is flooded upward from its outlets. A route that would make water climb (ground
    on the way up lying below ground already passed) is worse than any that does not, however long;
    among equals the shorter wins. Outlets are the ends at the mapped coast. A connected set that
    does not reach it drains to its lowest loose end that is a stream or lies in a lake or glacier.
    The other such ends take over only where going on to the first outlet would mean a climb, which
    is where a set joins two valleys.
    """
    points, ends = network(paths)
    height = levels(points, heights)
    widest = measured(paths)
    beside = [[] for _ in points]
    for index, (path, (a, b)) in enumerate(zip(paths, ends)):
        length = length_of(path)
        beside[a].append((b, length, index))
        beside[b].append((a, length, index))
    wide = [widest[key(point)] for point in points]
    # Ends of the pieces that came from river areas: a junction with one is no place for a river to stop.
    banked = {node for path, pair in zip(paths, ends) if path[:, 2].max() > 0 for node in pair}

    seen, sources, stats = [False] * len(points), [], collections.Counter()
    for start in range(len(points)):
        if seen[start]:
            continue
        seen[start], stack, component = True, [start], []
        while stack:
            node = stack.pop()
            component.append(node)
            for other, _, _ in beside[node]:
                if not seen[other]:
                    seen[other] = True
                    stack.append(other)
        sea = [i for i in component if at_sea(coast, points[i], wide[i], len(beside[i]) == 1)]
        loose = [i for i in component if len(beside[i]) == 1 and i not in sea
                 and (wide[i] <= BANK_WIDTH or still(*points[i], wide[i] / 2 + 30))]
        sources += [(0, i) for i in sea]
        if sea:
            stats["reach the sea"] += 1
        else:
            stats["end inland" if loose else "have no stream or lake end"] += 1
            tips = [i for i in component if len(beside[i]) == 1]  # None only in a closed loop.
            first = min(loose or tips or component, key=lambda i: (height[i], i))
            sources.append((0, first))
            loose = [i for i in loose if i != first]
        sources += [(CLIMB_STEPS, i) for i in loose]
        # A wide river that ends on open ground (sinking into outwash or lava) only where all else climbs.
        sources += [(CLIMB_STEPS + 2, i) for i in component if len(beside[i]) == 1 and i not in sea
                    and wide[i] > BANK_WIDTH and not still(*points[i], wide[i] / 2 + 30)]
        # Streams can all run down to a junction with nothing leading on: they end there, underground or
        # in a ditch the map keeps apart. Such a low junction beats sending one of them uphill.
        sources += [(CLIMB_STEPS + 1, i) for i in component if len(beside[i]) > 1 and i not in banked
                    and all(height[other] >= height[i] - 2 for other, _, _ in beside[i])]
    report(f"network: {len(ends)} pieces, {len(points)} nodes; " +
           ", ".join(f"{count} connected sets {name}" for name, count in sorted(stats.items())))

    # A key is (steps of climb, ground metres from the outlet); the peak is the highest ground passed.
    best = [(math.inf, math.inf)] * len(points)
    peak = list(height)
    through = [None] * len(points)
    queue = []
    for steps, i in sources:
        best[i] = (steps, 0.0)
        queue.append((steps, 0.0, i))
    heapq.heapify(queue)
    done = [False] * len(points)
    while queue:
        steps, distance, node = heapq.heappop(queue)
        if done[node] or (steps, distance) > best[node]:
            continue
        done[node] = True
        for other, length, index in beside[node]:
            if done[other]:
                continue
            climb = max(steps, math.ceil(max(0.0, peak[node] - height[other] - SLACK) / SLACK))
            if (climb, distance + length) < best[other]:
                best[other] = (climb, distance + length)
                peak[other] = max(peak[node], height[other])
                through[other] = (node, index)
                heapq.heappush(queue, (climb, distance + length, other))

    result = []
    for index, (path, (a, b)) in enumerate(zip(paths, ends)):
        if through[a] == (b, index):
            forward = True
        elif through[b] == (a, index):
            forward = False
        elif abs(height[a] - height[b]) > SLACK:  # A loop's other side, or a join of two valleys.
            forward = height[a] > height[b]
        else:
            forward = best[a] >= best[b]
        result.append(path if forward else path[::-1])
    return result


def check_network(paths, heights, coast, still, report):
    """Fails on a measured river that ends nowhere, or a line that climbs; lists what is allowed."""
    points, ends = network(paths)
    height = levels(points, heights)
    widest = measured(paths)
    outgoing = collections.Counter(a for a, _ in ends)
    degree = collections.Counter(node for pair in ends for node in pair)
    sinks = sorted({b for _, b in ends if not outgoing[b]})
    counts, bad = collections.Counter(), []
    for node in sinks:
        x, y = points[node]
        width = widest[key(points[node])]
        latitude, longitude = heights.place(x, y)
        if at_sea(coast, points[node], width, degree[node] == 1):
            counts["at the sea"] += 1
        elif still(x, y, width / 2 + 30):
            counts["in a lake or glacier"] += 1
        elif width <= BANK_WIDTH:
            counts["unmeasured streams ending on land"] += 1
        else:
            where = f"{latitude:.4f},{longitude:.4f}"
            counts["measured rivers ending on land"] += 1
            if where in SINKS:
                report(f"allowed end {where}, {width:.0f} m wide: {SINKS[where]}")
            else:
                bad.append(f"river {width:.0f} m wide ends at {where}")
    report("ends without a way on: " + ", ".join(f"{count} {name}" for name, count in sorted(counts.items())))
    for path, (a, b) in zip(paths, ends):
        climb = height[b] - height[a]
        if climb > 30:
            latitude, longitude = heights.place(*points[a])
            where = f"{latitude:.4f},{longitude:.4f}"
            text = f"line from {where} climbs {climb:.0f} m over {length_of(path):.0f} m"
            if where in CLIMBS:
                report(f"allowed {text}: {CLIMBS[where]}")
            else:
                bad.append(text)
    if bad:
        report(f"{len(bad)} faults:\n" + "\n".join(sorted(bad)))
        raise ValueError(f"{len(bad)} faults in the river network")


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
    wet = shapely.union_all(pieces)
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


# Measured rivers that end on land, and lines that climb more than 30 m, that the build lets
# through: reason to positions (latitude,longitude of the end, or of the line's upstream end).
SINKS = {
    "braided outwash below Dyngjujokull, mapped apart from the Jokulsa a Fjollum: arms that stop on sand or lava":
        "64.9112,-16.8135 64.9058,-16.8004 64.9067,-16.7947 64.9077,-16.7882 64.9085,-16.7826 "
        "64.9087,-16.7798 64.9084,-16.7767 64.9156,-16.7762 64.9082,-16.7751 64.9155,-16.7749 "
        "64.9067,-16.7694 64.9062,-16.7686 64.9108,-16.7673 64.9140,-16.7667 64.9057,-16.7665 "
        "64.9056,-16.7643 64.9057,-16.7626 64.9085,-16.7606 64.9068,-16.7597 64.9070,-16.7590 ",
    "a junction in a small ring of arms that has no end of its own":
        "64.1202,-21.8455 64.1164,-21.8407 64.0160,-19.8989 ",
    "the far end of river arms with no line, lake or coast mapped beyond it; not checked against imagery":
        "65.6455,-22.7732 65.1808,-21.6973 65.1840,-21.6863 64.2585,-21.1179 64.2556,-21.1165 "
        "65.0584,-20.8651 63.7816,-20.4688 63.7970,-20.4434 63.8142,-20.4153 63.8127,-20.4136 "
        "64.1336,-20.3319 63.9311,-20.2055 63.9311,-20.2052 64.9583,-19.5060 63.7335,-19.4295 "
        "64.2018,-19.2660 64.1996,-19.2639 64.1968,-19.2600 64.1878,-19.2595 64.1921,-19.2557 "
        "64.1947,-19.2557 63.4345,-18.7635 63.4230,-18.7336 63.4135,-18.7228 63.8293,-18.5092 "
        "63.8497,-18.4850 63.8496,-18.4848 63.8482,-18.4828 63.8526,-18.4602 63.8668,-18.4476 "
        "63.8669,-18.4474 63.8718,-18.4447 65.6665,-17.1809 65.6553,-17.1733 65.6555,-17.1733 "
        "65.6524,-17.1717 65.6254,-17.1634 65.6255,-17.1634 63.8714,-16.5749 66.0509,-15.6846 "
        "65.5190,-14.5415 ",
}
CLIMBS = {
    "a short stream or arm that the terrain model puts 30 to 40 m higher downstream; its direction may be wrong":
        "64.6411,-15.2945 65.0525,-20.8092 65.0552,-20.8158 65.2512,-21.6080 ",
    "the Jokulsa a Fjollum's delta, where the last point reads the bank above the water":
        "65.9767,-16.4666 ",
}
SINKS = {position: reason for reason, positions in SINKS.items() for position in positions.split()}
CLIMBS = {position: reason for reason, positions in CLIMBS.items() for position in positions.split()}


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
    lines, areas, lakes, falls, ice = read_map(cache, report)
    coast = read_coast(cache)
    check_direction("vertex order of the mapped lines", lines, heights, report)
    centres = river_areas(lines, areas, lakes, coast, report)
    paths = [np.column_stack((line, np.zeros(len(line)))) for line in lines] + centres
    still = Near(shapely.get_parts(shapely.boundary(lakes + ice)).tolist() + lakes + ice)
    paths = orient(paths, heights, coast, still, report)
    paths = chain(paths)
    check_direction("direction stored", paths, heights, report)
    check_network(paths, heights, coast, still, report)
    paths = [simplify(path) for path in paths]
    disc_cover(paths, areas, lakes, report)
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
