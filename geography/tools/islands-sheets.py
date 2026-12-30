"""Builds islandsdem-v1.txt: the version (ETag) and size of every file of ÍslandsDEM v1.0 that Earth Platform reads.

A line for each of the 70 sheets of the 2 m model, by its number, and one for each whole-country file. Worlds read exactly
these files: if one is ever replaced, its ETag changes and it is no longer read. ÍslandsDEM v1.0, Natural Science Institute of
Iceland (Náttúrufræðistofnun), CC BY 4.0.

    python3 -I islands-sheets.py > ../src/main/resources/io/earthplatform/geography/globe/islandsdem-v1.txt
"""
import gzip
import json
import time
import urllib.request

INDEX = "https://gis.lmi.is/geoserver/wfs?service=WFS&version=1.1.0&request=GetFeature&typeName=LMI_vektor:islandsdem_footprint" \
        "&outputFormat=application/json&srsName=EPSG:3057"
SHEET = "https://gis.lmi.is/gisdata/public/IslandsDEM/v1.0/IslandsDEMv1.0_2x2m_zmasl_isn2016_%s.tif"
COUNTRY = "https://ftp.lmi.is/gisdata/raster/IslandsDEMv1.0_%sm_isn2016_zmasl.tif"


def ask(url, method):
    request = urllib.request.Request(url, method=method, headers={"User-Agent": "earth-platform/coverage", "Accept-Encoding": "gzip"})
    for attempt in range(5):
        try:
            with urllib.request.urlopen(request, timeout=90) as reply:
                data = reply.read()
                return reply.headers, gzip.decompress(data) if data[:2] == b"\x1f\x8b" else data
        except OSError:
            if attempt == 4:
                raise
            time.sleep(5)


def main():
    lines = []
    for feature in json.loads(ask(INDEX, "GET")[1])["features"]:
        number, (west, south, east, north) = feature["properties"]["nr_reits"], feature["bbox"]
        assert feature["properties"]["dem"] == SHEET % number
        # The number is the sheet's place in rows of eleven from the north-west: ISN93 coordinates here, ISN2016 in the files.
        assert int(number) == round((680_000 - north) / 50_000) * 11 + round((west - 240_000) / 50_000), feature
        lines.append((number, SHEET % number))
    assert len(lines) == 70
    lines.sort()
    lines += [(size, COUNTRY % size) for size in ("10x10", "20x20", "50x50")]
    for name, url in lines:
        headers, _ = ask(url, "HEAD")
        assert headers["Accept-Ranges"] == "bytes", url
        print(name, headers["ETag"].strip('"'), headers["Content-Length"], flush=True)
        time.sleep(0.2)


if __name__ == "__main__":
    main()
