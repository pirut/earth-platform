"""Offline tests: python3 -m unittest discover -s scripts/surveys"""
import json
import struct
import unittest
from pathlib import Path

import qualify_surveys as q
from projections import project

# Independent reference: pyproj (PROJ) from each CRS's own geographic datum.
CONTROLS = {2193: ((-43.595, 170.1418), (1369288.518, 5169138.253)),
            3067: ((63.0970, 29.8080), (641726.727, 6999494.691)),
            3035: ((47.0742, 12.6947), (4525782.646, 2666017.281)),
            3057: ((63.532, -19.511), (474572.750, 336444.293)),
            2154: ((45.8326, 6.8652), (999929.385, 6533226.240))}


def tiff(epsg, compression=5, levels=2, x0=4525000.0, y0=2667000.0):
    """A little tiled float32 GeoTIFF with 1 m pixels, 1024 square, 512 tiles."""
    block = b"tile-bytes"
    out = bytearray(struct.pack("<2sHI", b"II", 42, 0))

    def put(data):
        at = len(out)
        out.extend(data)
        return at

    block_at, link = put(block), 4
    for level in range(levels):
        width = 1024 >> level
        count = (width // 512) ** 2
        tags = [(254, 4, [1 if level else 0]), (256, 4, [width]), (257, 4, [width]), (258, 3, [32]),
                (259, 3, [compression]), (277, 3, [1]), (317, 3, [3]), (322, 3, [512]), (323, 3, [512]),
                (324, 4, [block_at] * count), (325, 4, [len(block)] * count), (339, 3, [3])]
        if not level:
            tags += [(33550, 12, [1.0, 1.0, 0.0]), (33922, 12, [0.0, 0.0, 0.0, x0, y0, 0.0]),
                     (34735, 3, [1, 1, 0, 1, 3072, 0, 1, epsg])]
        entries = []
        for tag, kind, values in tags:
            data = struct.pack("<%d%s" % (len(values), {3: "H", 4: "I", 12: "d"}[kind]), *values)
            field = data.ljust(4, b"\0") if len(data) <= 4 else struct.pack("<I", put(data))
            entries.append(struct.pack("<HHI", tag, kind, len(values)) + field)
        at = put(struct.pack("<H", len(entries)) + b"".join(entries) + b"\0\0\0\0")
        struct.pack_into("<I", out, link, at)
        link = at + 2 + 12 * len(entries)
    return bytes(out), block


def server(data, status=206):
    def get(url, start, length):
        if status != 206:
            return status, {}, data[:length]
        body = data[start:start + length]
        return 206, {"content-range": "bytes %d-%d/%d" % (start, start + len(body) - 1, len(data))}, body
    return get


SOURCE = {"url": "https://example.invalid/a.tif", "epsg": 3035, "control": {"lat": 47.0742, "lon": 12.6947},
          "edition": {"kind": "dated-path"}, "bare_earth": {"pass": True}, "licence": "CC BY 4.0",
          "attribution": "credit", "links": ["https://example.invalid/"]}


class QualifyTest(unittest.TestCase):
    def test_projections_match_proj(self):
        for epsg, ((lat, lon), expected) in CONTROLS.items():
            for got, want in zip(project(epsg, lat, lon), expected):
                self.assertAlmostEqual(got, want, delta=0.01, msg=str(epsg))

    def test_qualifies_a_good_file_without_enabling_it(self):
        data, block = tiff(3035)
        r = q.qualify(SOURCE, server(data))
        self.assertNotIn("error", r)
        self.assertTrue(r["qualified"], r["gates"])
        self.assertFalse(r["runtime_enabled"])
        self.assertEqual(r["sample"]["bytes"], len(block))
        self.assertEqual(r["tiff"]["levels_m"], [1.0, 2.0])

    def test_each_failed_gate_disqualifies(self):
        data, _ = tiff(3035)
        cases = {"mod_reader_supports": (SOURCE, server(tiff(3035, compression=34887)[0])),
                 "projection_matches": (SOURCE, server(tiff(32633)[0])),
                 "tiled_with_overviews": (SOURCE, server(tiff(3035, levels=1)[0])),
                 "anonymous_range": (SOURCE, server(data, status=200)),
                 "covers_control": (SOURCE, server(tiff(3035, x0=0.0)[0])),
                 "immutable_edition": (dict(SOURCE, edition={"kind": "mutable"}), server(data)),
                 "bare_earth": (dict(SOURCE, bare_earth={"pass": False}), server(data))}
        for gate, (source, get) in cases.items():
            r = q.qualify(source, get)
            self.assertFalse(r["gates"][gate], gate)
            self.assertFalse(r["qualified"], gate)

    def test_a_changing_block_is_not_stable(self):
        data, block = tiff(3035)
        good = server(data)

        def get(url, start, length):
            status, headers, body = good(url, start, length)
            # The first copy comes from the header read; only the block's own re-read differs.
            return status, headers, body[::-1] if body == block else body

        self.assertFalse(q.qualify(SOURCE, get)["gates"]["stable_repeat_read"])

    def test_catalog_matches_sources_and_keeps_everything_off(self):
        here = Path(q.__file__).parent
        sources = json.loads((here / "sources.json").read_text())
        catalog = json.loads((here / "catalog.json").read_text())["sources"]
        self.assertEqual(set(sources), set(catalog))
        for key, entry in catalog.items():
            self.assertEqual(entry["url"], sources[key]["url"])
            self.assertFalse(entry["runtime_enabled"])
            self.assertEqual(entry["qualified"], all(entry["gates"].values()))


if __name__ == "__main__":
    unittest.main()
