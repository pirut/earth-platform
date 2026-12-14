# SPDX-License-Identifier: LGPL-3.0-only
"""LGPL-3.0-only. Strict offline Earth elevation snapshots; no runtime wiring."""
import hashlib
import json
import math
from pathlib import Path
import numpy as np

ID = 'usgs-1m-offline-v1'


class MissingTerrainError(IOError):
    """A covered sample is unavailable; callers must defer, never fill or persist it."""


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), allow_nan=False).encode()


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def validate_array(array, width, height):
    if array.shape != (height, width) or array.dtype != np.dtype('<f4'):
        raise MissingTerrainError('Wrong dimensions or dtype')
    if not np.isfinite(array).all() or (array < -500).any() or (array > 9000).any():
        raise MissingTerrainError('Missing, non-finite, nodata or implausible elevations')


class Snapshot:
    """Coverage is the acquired UTM rectangle, never the source's bounding box.

    Manifest bytes are part of the caller's explicit version pin. An absent file,
    bad hash or unsupported datum inside that rectangle is an error. Outside it,
    sample() returns None so a future composite can choose its normal source.
    This deliberately has no Minecraft binding, geoid conversion or sea logic.
    """
    def __init__(self, path, *, enabled=False, world=None, manifest_sha256=None):
        if enabled is not True or world != 'earth':
            raise ValueError('Explicit Earth-only opt-in required')
        self.path = Path(path)
        raw = self.path.read_bytes()
        if not manifest_sha256 or sha256(raw) != manifest_sha256:
            raise MissingTerrainError('Missing or changed manifest pin')
        self.m = json.loads(raw)
        m = self.m
        if (m.get('id') != ID or m.get('schema') != 1 or
            m.get('status') != 'experimental-offline' or
            m.get('horizontal_crs') != 'EPSG:26910' or
            m.get('vertical_datum') != 'NAVD88' or m.get('units') != 'metres' or
            m.get('resolution_metres') != 1 or m.get('license') != 'public-domain-USGS'):
            raise MissingTerrainError('Unknown version, CRS, datum, units or license')
        if m.get('credits') != ['CREDITS.md', 'THIRD_PARTY_NOTICES.md',
                                 'minecraft/src/main/templates/META-INF/neoforge.mods.toml']:
            raise MissingTerrainError('All three source credits are required')
        width, height = m['width'], m['height']
        if type(width) is not int or type(height) is not int or not (2 <= width <= 2048 and 2 <= height <= 2048):
            raise MissingTerrainError('Unbounded snapshot dimensions')
        bounds = m['bounds_utm']
        if (len(bounds) != 4 or not all(math.isfinite(v) for v in bounds) or
            bounds[2] - bounds[0] != width or bounds[3] - bounds[1] != height):
            raise MissingTerrainError('Coverage and native grid disagree')
        # A versioned directory cannot accidentally pick another source's cache.
        if self.path.parent.name != ID + '-' + m['array_sha256'][:16]:
            raise MissingTerrainError('Wrong versioned cache directory')
        self.array = None

    def _load(self):
        if self.array is None:
            file = self.path.parent / 'height.f32'
            expected = self.m['width'] * self.m['height'] * 4
            try:
                if file.stat().st_size != expected:
                    raise MissingTerrainError('Wrong cached byte length')
                data = file.read_bytes()
            except OSError as exc:
                raise MissingTerrainError('Covered terrain cache miss') from exc
            if sha256(data) != self.m['array_sha256']:
                raise MissingTerrainError('Corrupt cached terrain')
            array = np.frombuffer(data, dtype='<f4').reshape(self.m['height'], self.m['width'])
            validate_array(array, self.m['width'], self.m['height'])
            self.array = array
        return self.array

    def sample(self, easting, northing):
        if not math.isfinite(easting) or not math.isfinite(northing):
            raise ValueError('Non-finite coordinate')
        west, south, east, north = self.m['bounds_utm']
        if not (west <= easting < east and south < northing <= north):
            return None
        # Native 1 m cell sampling. No Web Mercator/z15 conversion.
        return float(self._load()[math.floor(north - northing), math.floor(easting - west)])
