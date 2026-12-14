"""Freeze the newest production swissALTI3D 2 m edition of each LV95 square.

Run with a new, empty cache directory. Requires requests. Retain old lists for
saved worlds and assign a new ID if the output changes. © swisstopo.
"""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import re
import sys

import requests
from requests.adapters import HTTPAdapter
from urllib3.util.retry import Retry

root = "https://data.geo.admin.ch/api/stac/v1/collections/ch.swisstopo.swissalti3d"
cache = Path(sys.argv[1])
cache.mkdir(parents=True, exist_ok=True)


def editions(year):
    session = requests.Session()
    retries = Retry(total=5, backoff_factor=1, status_forcelist=(429, 500, 502, 503, 504))
    session.mount("https://", HTTPAdapter(max_retries=retries))
    url = f"{root}/items?limit=100&datetime={year}-01-01T00:00:00Z/{year}-12-31T23:59:59Z"
    cells = set()
    page = 0
    while url:
        local = cache / f"{year}-{page:04}.txt"
        if not local.exists():
            response = session.get(url, timeout=60)
            response.raise_for_status()
            content = response.json()
            next_url = next((a["href"] for a in content["links"] if a["rel"] == "next"), "")
            ids = []
            for item in content["features"]:
                name = item["id"]
                assert re.fullmatch(f"swissalti3d_{year}_[0-9]{{4}}-[0-9]{{4}}", name)
                asset = name + "_2_2056_5728.tif"
                if asset in item["assets"]:
                    expected = f"https://data.geo.admin.ch/ch.swisstopo.swissalti3d/{name}/{asset}"
                    assert item["assets"][asset]["href"] == expected
                    ids.append(name.split("_")[-1])
            local.write_text("\n".join([next_url, *ids]) + "\n")
        url, *ids = local.read_text().splitlines()
        cells.update(ids)
        page += 1
    print(year, len(cells), flush=True)
    return year, cells


with ThreadPoolExecutor(max_workers=4) as pool:
    latest = {}
    for year, cells in pool.map(editions, range(2019, 2027)):
        latest.update(dict.fromkeys(cells, year))
assert len(latest) > 40000
rows = {}
for cell, year in sorted(latest.items()):
    east, north = map(int, cell.split("-"))
    rows.setdefault(north, {})[east] = year
out = Path(__file__).resolve().parents[1] / "src/main/resources/io/earthplatform/geography/globe/swissalti3d-v1.txt"
with out.open("w") as stream:
    for north, row in sorted(rows.items()):
        start = min(row)
        years = "".join(chr(65 + row[east] - 2019) if east in row else "." for east in range(start, max(row) + 1))
        stream.write(f"{north} {start} {years}\n")
print(len(latest), "squares")
