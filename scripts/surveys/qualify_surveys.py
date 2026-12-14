#!/usr/bin/env python3
"""Qualify survey elevation sources from anonymous HTTP range reads. Stdlib only, Python 3.9+.

    python3 qualify_surveys.py                       # probe every source, print the catalog
    python3 qualify_surveys.py austria --out c.json --samples DIR

A source is "qualified" only when every gate passes. Qualification never enables anything at runtime.
"""
import argparse
import datetime
import hashlib
import json
import struct
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

from projections import project

HERE = Path(__file__).resolve().parent
UA = "survey-qualify/1"
MAX_READ = 4 << 20  # never pull more than this in one request
# What FloatCogs/CogHeader in the mod reads today: tiled, one float32 band, none or LZW.
READER_COMPRESSION = {1, 5}
COMPRESSION = {1: "none", 5: "LZW", 7: "JPEG", 8: "Deflate", 32946: "Deflate", 34887: "LERC", 50000: "ZSTD"}
TYPES = {1: "B", 2: "c", 3: "H", 4: "I", 5: "II", 8: "h", 9: "i", 11: "f", 12: "d", 16: "Q", 17: "q", 18: "Q"}


class Unreadable(Exception):
    pass


def http_get(url, start, length):
    """One anonymous range request: (status, lower-case headers, body capped at length)."""
    req = urllib.request.Request(url, headers={"Range": "bytes=%d-%d" % (start, start + length - 1),
                                              "User-Agent": UA, "Accept-Encoding": "identity"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.status, {k.lower(): v for k, v in r.headers.items()}, r.read(length)
    except urllib.error.HTTPError as e:
        return e.code, {k.lower(): v for k, v in e.headers.items()}, b""


class Remote:
    def __init__(self, url, get=http_get, pause=0.0):
        self.url, self.get, self.pause = url, get, pause
        self.head, self.requests, self.bytes, self.first = b"", 0, 0, None

    def read(self, start, length):
        if length > MAX_READ:
            raise Unreadable("refusing a %d byte read" % length)
        if start + length <= len(self.head):
            return self.head[start:start + length]
        time.sleep(self.pause)
        status, headers, body = self.get(self.url, start, length)
        self.requests += 1
        self.bytes += len(body)
        if self.first is None:
            self.first = (status, headers)
        if status != 206:
            raise Unreadable("range request answered HTTP %d" % status)
        if not headers.get("content-range", "").startswith("bytes %d-" % start):
            raise Unreadable("wrong Content-Range %r" % headers.get("content-range"))
        if start == 0:
            self.head = body
        return body


def parse_tiff(remote):
    """Directories of a classic or BigTIFF, fetching only what they point at."""
    remote.read(0, 65536)
    order = {b"II": "<", b"MM": ">"}.get(remote.head[:2])
    if order is None:
        raise Unreadable("not a TIFF")

    def unpack(fmt, at):
        return struct.unpack(order + fmt, remote.read(at, struct.calcsize("=" + fmt)))

    magic = unpack("H", 2)[0]
    if magic not in (42, 43):
        raise Unreadable("bad TIFF magic %d" % magic)
    big = magic == 43
    offset = unpack("Q", 8)[0] if big else unpack("I", 4)[0]
    ifds = []
    while offset and len(ifds) < 32:
        count = unpack("Q", offset)[0] if big else unpack("H", offset)[0]
        if count > 512:
            raise Unreadable("implausible directory")
        entry, size, inline = (offset + 8, 20, 8) if big else (offset + 2, 12, 4)
        tags = {}
        for i in range(count):
            at = entry + i * size
            tag, kind = unpack("HH", at)
            n = unpack("Q" if big else "I", at + 4)[0]
            fmt = TYPES.get(kind)
            if fmt is None:
                continue
            total = struct.calcsize("=" + fmt) * n
            value_at = at + size - inline
            if total > inline:
                value_at = unpack("Q" if big else "I", value_at)[0]
            tags[tag] = (kind, n, value_at, fmt)
        ifds.append(tags)
        offset = unpack("Q" if big else "I", entry + count * size)[0]

    def values(tags, tag, default=None, index=None):
        if tag not in tags:
            return default
        kind, n, at, fmt = tags[tag]
        width = struct.calcsize("=" + fmt)
        if index is not None:  # one element of a large block table
            return unpack(fmt, at + index * width)[0]
        if kind == 2:
            return remote.read(at, n).rstrip(b"\0").decode("latin-1")
        return list(unpack(fmt * n, at))

    return {"ifds": ifds, "values": values, "big": big, "order": order}


def describe(tiff):
    ifds, v = tiff["ifds"], tiff["values"]
    if not ifds:
        raise Unreadable("no directories")
    main = ifds[0]
    info = {"bigtiff": tiff["big"], "width": v(main, 256)[0], "height": v(main, 257)[0],
            "bits": v(main, 258, [1])[0], "sample_format": v(main, 339, [1])[0], "bands": v(main, 277, [1])[0],
            "compression": v(main, 259, [1])[0], "predictor": v(main, 317, [1])[0],
            "tile": [v(main, 322, [0])[0], v(main, 323, [0])[0]], "nodata": v(main, 42113)}
    info["compression_name"] = COMPRESSION.get(info["compression"], str(info["compression"]))
    scale, tie, matrix = v(main, 33550), v(main, 33922), v(main, 34264)
    keys = v(main, 34735)
    geo = {keys[i]: keys[i + 3] for i in range(4, len(keys or []), 4) if keys[i + 1] == 0}
    info["epsg"] = geo.get(3072) or geo.get(2048)
    info["vertical_epsg"] = geo.get(4096)
    if scale and tie:
        x0, y0 = tie[3] - tie[0] * scale[0], tie[4] + tie[1] * scale[1]
        sx, sy = scale[0], scale[1]
    elif matrix and matrix[1] == 0 and matrix[4] == 0:
        x0, y0, sx, sy = matrix[3], matrix[7], matrix[0], -matrix[5]
    else:
        x0 = y0 = sx = sy = None
    if sx:
        if geo.get(1025) == 2:  # PixelIsPoint: move to the pixel's outer corner
            x0, y0 = x0 - sx / 2, y0 + sy / 2
        info.update(origin=[x0, y0], pixel_m=[sx, sy])
        info["bounds"] = [x0, y0 - sy * info["height"], x0 + sx * info["width"], y0]
        info["levels_m"] = [round(sx * info["width"] / v(i, 256)[0], 3) for i in ifds if not v(i, 254, [0])[0] & 4]
    info["tiled"] = 324 in main
    return info


def sample_block(remote, tiff, info, x, y):
    """The full-resolution tile (or strip) under projected point (x, y), read twice."""
    v, main = tiff["values"], tiff["ifds"][0]
    col = int((x - info["origin"][0]) // info["pixel_m"][0])
    row = int((info["origin"][1] - y) // info["pixel_m"][1])
    if not (0 <= col < info["width"] and 0 <= row < info["height"]):
        raise Unreadable("control point outside the file")
    if info["tiled"]:
        w, h = info["tile"]
        index = (row // h) * ((info["width"] + w - 1) // w) + col // w
        offset, length = v(main, 324, index=index), v(main, 325, index=index)
    else:
        per = v(main, 278, [info["height"]])[0]
        index = row // per
        offset, length = v(main, 273, index=index), v(main, 279, index=index)
    if not length:
        raise Unreadable("sample block is empty")
    first = remote.read(offset, length)
    time.sleep(remote.pause)
    status, _, again = remote.get(remote.url, offset, length)
    remote.requests += 1
    remote.bytes += len(again)
    return {"index": index, "offset": offset, "bytes": length, "sha256": hashlib.sha256(first).hexdigest(),
            "repeat_matches": status == 206 and again == first}, first


def gates(result, source):
    t, s = result.get("tiff") or {}, result.get("sample") or {}
    return {
        "anonymous_range": result.get("status") == 206,
        "stable_repeat_read": bool(s.get("repeat_matches")),
        "projection_matches": t.get("epsg") == source["epsg"],
        "covers_control": bool(s),
        "float32": t.get("bits") == 32 and t.get("sample_format") == 3 and t.get("bands") == 1,
        "tiled_with_overviews": bool(t.get("tiled")) and len(t.get("levels_m", [])) > 1,
        "immutable_edition": source["edition"]["kind"] != "mutable",
        "bare_earth": source["bare_earth"]["pass"],
        "licence_and_attribution": bool(source["licence"] and source["attribution"] and source["links"]),
        "mod_reader_supports": bool(t.get("tiled")) and t.get("compression") in READER_COMPRESSION,
    }


def qualify(source, get=http_get, pause=0.0, samples=None, key="sample"):
    result = dict(source)
    remote = Remote(source["url"], get, pause)
    started = time.monotonic()
    try:
        tiff = parse_tiff(remote)
        result["tiff"] = info = describe(tiff)
        x, y = project(source["epsg"], source["control"]["lat"], source["control"]["lon"])
        result["control_projected"] = [round(x, 2), round(y, 2)]
        result["sample"], body = sample_block(remote, tiff, info, x, y)
        if samples:
            samples.mkdir(parents=True, exist_ok=True)
            (samples / (key + ".block")).write_bytes(body)
    except (Unreadable, OSError, struct.error, KeyError, TypeError, IndexError) as e:
        result["error"] = "%s: %s" % (type(e).__name__, e)
    if remote.first:
        status, headers = remote.first
        result["status"] = status
        total = headers.get("content-range", "").rpartition("/")[2]
        result["http"] = {"total_bytes": int(total) if total.isdigit() else None,
                          **{k: headers.get(k) for k in ("etag", "last-modified", "content-type", "cache-control")}}
    result["transfer"] = {"requests": remote.requests, "bytes": remote.bytes,
                          "seconds": round(time.monotonic() - started, 2)}
    result["gates"] = gates(result, source)
    result["qualified"] = all(result["gates"].values())
    result["runtime_enabled"] = False
    return result


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("keys", nargs="*")
    p.add_argument("--sources", type=Path, default=HERE / "sources.json")
    p.add_argument("--out", type=Path)
    p.add_argument("--samples", type=Path, help="save each sample tile's raw bytes here")
    p.add_argument("--pause", type=float, default=1.0, help="seconds between requests (IGN allows 1/s)")
    a = p.parse_args(argv)
    sources = json.loads(a.sources.read_text())
    unknown = set(a.keys) - set(sources)
    if unknown:
        p.error("unknown source(s): " + ", ".join(sorted(unknown)))
    catalog = {"measured_utc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
               "sources": {k: qualify(sources[k], pause=a.pause, samples=a.samples, key=k)
                           for k in (a.keys or sources)}}
    text = json.dumps(catalog, indent=1, ensure_ascii=False) + "\n"
    if a.out:
        a.out.write_text(text)
    else:
        sys.stdout.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
