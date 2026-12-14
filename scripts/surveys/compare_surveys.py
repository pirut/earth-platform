#!/usr/bin/env python3
"""Decode each sampled tile and plot it beside the Terrarium composite the game reads today.

    uv run --with numpy,pillow,imagecodecs,pyproj compare_surveys.py catalog.json BLOCK_DIR out.png
"""
import io
import json
import math
import sys
import urllib.request
from pathlib import Path

import imagecodecs
import numpy as np
from PIL import Image, ImageDraw
from pyproj import Transformer


def decode(tiff, body):
    w, h = tiff["tile"]
    c, p = tiff["compression_name"], tiff["predictor"]
    if c == "LERC":
        return np.asarray(imagecodecs.lerc_decode(body), np.float32)
    raw = {"LZW": imagecodecs.lzw_decode, "none": bytes}[c](body)
    if p == 3:
        a = imagecodecs.floatpred_decode(np.frombuffer(raw, np.float32).reshape(h, w))
    else:
        assert p == 1, "predictor"
        a = np.frombuffer(raw, "<f4").reshape(h, w)
    return np.asarray(a, np.float32)


def terrarium(lon, lat, z=15):
    n = 2 ** z * 256
    px = (lon + 180) / 360 * n - 0.5
    py = (1 - np.arcsinh(np.tan(np.radians(lat))) / math.pi) / 2 * n - 0.5
    tx0, tx1 = int(px.min()) // 256, (int(px.max()) + 1) // 256
    ty0, ty1 = int(py.min()) // 256, (int(py.max()) + 1) // 256
    mosaic = np.zeros(((ty1 - ty0 + 1) * 256, (tx1 - tx0 + 1) * 256), np.float32)
    for ty in range(ty0, ty1 + 1):
        for tx in range(tx0, tx1 + 1):
            url = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/%d/%d/%d.png" % (z, tx, ty)
            rgb = np.asarray(Image.open(io.BytesIO(urllib.request.urlopen(url, timeout=60).read())).convert("RGB"), np.float32)
            mosaic[(ty - ty0) * 256:(ty - ty0 + 1) * 256, (tx - tx0) * 256:(tx - tx0 + 1) * 256] = (
                rgb[..., 0] * 256 + rgb[..., 1] + rgb[..., 2] / 256 - 32768)
    px, py = px - tx0 * 256, py - ty0 * 256
    x, y = np.floor(px).astype(int), np.floor(py).astype(int)
    fx, fy = px - x, py - y
    return ((mosaic[y, x] * (1 - fx) + mosaic[y, x + 1] * fx) * (1 - fy)
            + (mosaic[y + 1, x] * (1 - fx) + mosaic[y + 1, x + 1] * fx) * fy)


def shade(a, m):
    gy, gx = np.gradient(a, m)
    lit = (gx + gy + 1) / np.sqrt(gx * gx + gy * gy + 1) / math.sqrt(3)  # sun from the north-west
    return Image.fromarray((30 + 220 * np.clip(lit, 0, 1)).astype(np.uint8)).resize((512, 512), Image.NEAREST)


def main(catalog_path, blocks, out):
    catalog = json.loads(Path(catalog_path).read_text())
    rows, stats = [], {}
    for key, s in catalog["sources"].items():
        if "sample" not in s or s["tiff"]["compression_name"] not in ("LZW", "LERC", "none"):
            continue
        if not s["bare_earth"]["pass"]:
            continue
        t = s["tiff"]
        a = decode(t, (Path(blocks) / (key + ".block")).read_bytes())
        w, h = t["tile"]
        sx, sy = t["pixel_m"]
        per_row = (t["width"] + w - 1) // w
        col0, row0 = (s["sample"]["index"] % per_row) * w, (s["sample"]["index"] // per_row) * h
        xs = t["origin"][0] + (col0 + np.arange(w) + 0.5) * sx
        ys = t["origin"][1] - (row0 + np.arange(h) + 0.5) * sy
        gx, gy = np.meshgrid(xs, ys)
        lon, lat = Transformer.from_crs(s["epsg"], 4326, always_xy=True).transform(gx, gy)
        base = terrarium(lon, lat)
        bad = ~np.isfinite(a) | (a <= float(t["nodata"]) + 1e-3)
        d = (a - base)[~bad]
        stats[key] = {"window_m": w * sx, "nodata_pixels": int(bad.sum()),
                      "survey_min_max_m": [round(float(a[~bad].min()), 1), round(float(a[~bad].max()), 1)],
                      "mean_difference_m": round(float(d.mean()), 2),
                      "mean_abs_difference_m": round(float(np.abs(d).mean()), 2),
                      "p95_abs_difference_m": round(float(np.percentile(np.abs(d), 95)), 2)}
        a = np.where(bad, base, a)
        row = Image.new("RGB", (1032, 548), "white")
        row.paste(shade(base, sx), (0, 36))
        row.paste(shade(a, sx), (520, 36))
        draw = ImageDraw.Draw(row)
        place = "%s, %s (%d m square)" % (s["control"]["name"], key, w * sx)
        draw.text((4, 4), place + " | current Terrarium composite z15", fill="black")
        draw.text((524, 4), "survey %g m | %s" % (sx, "QUALIFIED" if s["qualified"] else "research only"), fill="black")
        draw.text((4, 20), "height difference mean abs %.2f m, p95 %.2f m" % (
            stats[key]["mean_abs_difference_m"], stats[key]["p95_abs_difference_m"]), fill="black")
        rows.append(row)
    sheet = Image.new("RGB", (1032, 556 * len(rows)), "white")
    for i, row in enumerate(rows):
        sheet.paste(row, (0, 556 * i))
    sheet.save(out)
    print(json.dumps(stats, indent=1))
    Path(out).with_suffix(".json").write_text(json.dumps(stats, indent=1) + "\n")


if __name__ == "__main__":
    main(*sys.argv[1:4])
