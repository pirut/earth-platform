#!/usr/bin/env python3
"""Download and pack Iceland's mapped rivers for the game.

Input: IS 50V Vatnafar 1:50,000, release 29.01.2025, Natural Science Institute of
Iceland (Natturufraedistofnun), CC BY 4.0.
https://gatt.natt.is/geonetwork/srv/api/records/83E61CBF-8498-4259-A40C-3B628EA34FB7
IS 50V Strandlina (coastline), release 23.11.2026, same institute and licence, only to
find where river areas open onto the sea; none of it is stored.
https://gatt.natt.is/geonetwork/srv/api/records/FE3E66F8-7749-409A-8795-02207CE27613

Usage: iceland-rivers.py [--cache DIR] OUTPUT.bin.gz

Kept: river and stream lines, and river areas, turned into centre lines with the width
of the area; waterfall and rapids points. Dropped: ditches and canals, lakes, glaciers,
islands, man-made water, springs. Coordinates are rounded and lines simplified.

A river area gets one line down each arm that is wider than about 20 m. Not covered: arms
and backwaters narrower than that beside a wider line, and the fringes of an area outside
half the stored width of its lines. The build reports how much.

Pages already in the cache are not downloaded again, so an interrupted run resumes. The
output depends only on the cached files (and the library versions).
Requires numpy 2.6, scipy 1.18 and shapely 2.2.

The data has no flow direction. The order of a line's vertices is only the order it is drawn
in: each line starts at its smaller end (by x, then z).
"""
import argparse
import collections
import gzip
import json
import math
import os
import struct
import time
import urllib.parse
import urllib.request
from pathlib import Path

import numpy as np
import shapely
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
    """One GET with a generic user agent, tried again after a pause; returns the bytes and the page."""
    query = urllib.parse.urlencode({
        "service": "WFS", "version": "2.0.0", "request": "GetFeature", "typeNames": layer,
        "outputFormat": "application/json", "srsName": "EPSG:3857", "sortBy": "objectid",
        "propertyName": LAYERS[layer], "count": PAGES.get(layer, PAGE), "startIndex": start,
    })
    request = urllib.request.Request(WFS + "?" + query, headers={"User-Agent": USER_AGENT})
    for attempt in range(5):
        try:
            with urllib.request.urlopen(request, timeout=300) as response:
                body = response.read()
            return body, json.loads(body)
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
ARM = 20.0  # Ground metres: a river arm this wide gets its own line.
NOMINAL = 3.0  # Ground metres of half-width the reader gives a line with no width.
BANK_WIDTH = 6.0  # Ground metres of width stored where a mapped stream meets an area's bank.
NECK = 150.0  # Ground metres across which the middle of one area is rejoined, through its water.
THIN = 15.0  # Ground metres: the cell in which one point stands for a piece of a middle when necks are sought.
NECK_WAYS = 8  # Ways tried between two pieces, shortest first, for one that stays in the water.


def ground(y):
    """Ground metres per Mercator metre at northing y."""
    return 1 / math.cosh(y / RADIUS)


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
    """River lines, river areas, lakes and falls. A mapped line's vertex order says nothing about its flow."""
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


def area_lines(polygon, contacts, lake_points, coast, stats):
    """Centre lines of one river area, in no particular direction, as arrays of (x, y, ground width).

    "out" and "in" say only whether a mapped line touches the area with its first or its last vertex."""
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


def chain(paths):
    """Joins paths wherever exactly two ends meet and they are of different paths."""
    meeting = collections.defaultdict(list)
    for i, path in enumerate(paths):
        for end in (0, -1):
            meeting[key(path[end])].append((i, end))
    done, out = set(), []
    for first in range(len(paths)):
        if first in done:
            continue
        done.add(first)
        parts = collections.deque([paths[first]])
        for side in (-1, 0):  # Past its last vertex, then past its first.
            i, end = first, side
            while True:
                here = meeting[key(paths[i][end])]
                if len(here) != 2:
                    break
                other, at = here[1] if here[0] == (i, end) else here[0]
                if other in done:
                    break
                done.add(other)
                i, end = other, -1 if at == 0 else 0
                if side == -1:
                    parts.append(paths[other] if at == 0 else paths[other][::-1])
                else:
                    parts.appendleft(paths[other] if at == -1 else paths[other][::-1])
        joined = [parts.popleft()]
        for part in parts:
            # Where a measured and an unmeasured stretch meet, the shared vertex keeps the width.
            joined[-1] = joined[-1].copy()
            joined[-1][-1, 2] = max(joined[-1][-1, 2], part[0, 2])
            joined.append(part[1:])
        out.append(np.vstack(joined))
    return out


def pin_falls(paths, falls):
    """Gives a line a vertex where it passes closest to each fall inside its channel, so that simplifying
    cannot move the channel off the fall. Returns the paths and, for each, which vertices to keep."""
    tree = shapely.STRtree([shapely.LineString(path[:, :2]) for path in paths])
    reach = max(path[:, 2].max() for path in paths) / 2
    wanted = collections.defaultdict(list)
    for _, x, y in falls:
        metre, point, best = ground(y), np.array((x, y)), None
        for i in sorted(tree.query(shapely.Point(point), predicate="dwithin", distance=max(reach, NOMINAL) / metre)):
            start, step = paths[i][:-1], np.diff(paths[i], axis=0)
            squared = (step[:, :2] ** 2).sum(axis=1)
            t = np.clip(((point - start[:, :2]) * step[:, :2]).sum(axis=1) / np.where(squared > 0, squared, 1), 0, 1)
            distance = np.linalg.norm(start[:, :2] + t[:, None] * step[:, :2] - point, axis=1) * metre
            a, b = start[:, 2], paths[i][1:, 2]
            width = np.where((a > 0) & (b > 0), a + t * (b - a), np.where(t < 0.5, a, b))
            inside = np.flatnonzero(distance <= np.where(width > 0, width / 2, NOMINAL))
            if len(inside):
                v = int(inside[np.argmin(distance[inside])])
                if best is None or distance[v] < best[0]:
                    best = distance[v], i, v, float(t[v]), width[v]
        if best is not None:
            wanted[best[1]].append(best[2:])
    paths, pins = list(paths), [np.zeros(len(path), bool) for path in paths]
    for i, found in wanted.items():
        path = paths[i]
        along = np.arange(len(path), dtype=float)
        added = [(v + t, [*(path[v, :2] + t * (path[v + 1, :2] - path[v, :2])), width]) for v, t, width in found]
        pins[i][[int(at) for at, _ in added if at == int(at)]] = True
        added = sorted({at: vertex for at, vertex in added if at != int(at)}.items())
        if added:
            order = np.argsort(np.concatenate((along, [at for at, _ in added])), kind="stable")
            paths[i] = np.vstack((path, [vertex for _, vertex in added]))[order]
            pins[i] = np.concatenate((pins[i], np.ones(len(added), bool)))[order]
    return paths, pins


def simplify(path, pinned):
    """Douglas-Peucker on the course and the width together; pinned vertices stay."""
    scale = ground(path[0, 1])
    point = path * [scale / TOLERANCE, scale / TOLERANCE, 1 / WIDTH_TOLERANCE]
    keep = pinned.copy()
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
            # Vertices that round to one place keep the widest of their widths, so that no measured width is lost.
            widest = np.maximum.reduceat(width, np.flatnonzero(moved))
            record = x[moved].tolist(), z[moved].tolist(), widest.tolist()
            # The smaller end first, so that nobody reads a meaning into the order.
            vertices = list(zip(*record))
            if vertices[::-1] < vertices:
                record = tuple(values[::-1] for values in record)
            records.append(record)
    # Neighbours next to each other compress better; the order is part of the data's version.
    records.sort(key=lambda r: (r[1][0] >> 12, r[0][0] >> 12, r[1][0], r[0][0], r[1], r[0], r[2]))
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


def build(cache, output, report=print):
    lines, areas, lakes, falls = read_map(cache, report)
    centres = river_areas(lines, areas, lakes, read_coast(cache), report)
    paths = [np.column_stack((line, np.zeros(len(line)))) for line in lines] + centres
    del lines, centres
    paths = [simplify(path, pinned) for path, pinned in zip(*pin_falls(chain(paths), falls))]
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
