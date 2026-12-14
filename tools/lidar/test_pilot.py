# SPDX-License-Identifier: LGPL-3.0-only
"""LGPL-3.0-only. Standalone fault, identity, coverage and range-budget checks."""
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import numpy as np
from ranges import Ranges, RangeError, digest
from snapshot import Snapshot, MissingTerrainError, ID, canonical

URL = 'https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/test.tif'


class Response(io.BytesIO):
    def __init__(self, data, status=206, content_range='bytes 0-3/100'):
        super().__init__(data)
        self.status = status
        self.headers = {'Content-Range': content_range}


class RangeTests(unittest.TestCase):
    def test_budget_stops_request_before_network(self):
        source = Ranges(URL, limit=3)
        with patch('urllib.request.urlopen') as network:
            with self.assertRaises(RangeError):
                source.get(0, 3)
            network.assert_not_called()

    def test_budget_is_cumulative(self):
        source = Ranges(URL, limit=7)
        with patch('urllib.request.urlopen', return_value=Response(b'abcd')) as network:
            source.get(0, 3)
            with self.assertRaises(RangeError):
                source.get(0, 3)
            self.assertEqual(network.call_count, 1)

    def test_reject_full_download(self):
        with patch('urllib.request.urlopen', return_value=Response(b'abcd', status=200)):
            with self.assertRaises(RangeError):
                Ranges(URL).get(0, 3)

    def test_reject_wrong_range(self):
        with patch('urllib.request.urlopen', return_value=Response(b'abcd', content_range='bytes 1-4/100')):
            with self.assertRaises(RangeError):
                Ranges(URL).get(0, 3)

    def test_reject_truncation_and_oversize(self):
        for data in [b'ab', b'abcde']:
            with self.subTest(data=data), patch('urllib.request.urlopen', return_value=Response(data)):
                with self.assertRaises(RangeError):
                    Ranges(URL).get(0, 3)

    def test_reject_changed_bytes(self):
        with patch('urllib.request.urlopen', return_value=Response(b'abcd')):
            with self.assertRaises(RangeError):
                Ranges(URL, pins={'0-3': digest(b'xxxx')}).get(0, 3)

    def test_reject_unpinned_range_before_network(self):
        with patch('urllib.request.urlopen') as network:
            with self.assertRaises(RangeError):
                Ranges(URL, pins={}).get(0, 3)
            network.assert_not_called()

    def test_accept_sha_pinned_range(self):
        with patch('urllib.request.urlopen', return_value=Response(b'abcd')):
            source = Ranges(URL, pins={'0-3': digest(b'abcd')})
            self.assertEqual(source.get(0, 3), b'abcd')
            self.assertEqual(source.bytes, 4)

    def test_object_size_changes(self):
        source = Ranges(URL)
        source.size = 99
        with patch('urllib.request.urlopen', return_value=Response(b'abcd')):
            with self.assertRaises(RangeError):
                source.get(0, 3)

    def test_source_allowlist(self):
        with self.assertRaises(ValueError):
            Ranges('https://example.com/big.tif')


class SnapshotTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.array = np.array([[100, 101], [102, 103]], dtype='<f4')
        self.m = dict(schema=1, id=ID, status='experimental-offline',
                      horizontal_crs='EPSG:26910', vertical_datum='NAVD88', units='metres',
                      resolution_metres=1, license='public-domain-USGS', width=2, height=2,
                      bounds_utm=[500000, 5200000, 500002, 5200002],
                      array_sha256=digest(self.array.tobytes()),
                      credits=['CREDITS.md', 'THIRD_PARTY_NOTICES.md',
                               'minecraft/src/main/templates/META-INF/neoforge.mods.toml'])
        self.directory = Path(self.temp.name) / (ID + '-' + self.m['array_sha256'][:16])
        self.directory.mkdir()
        self.path = self.directory / 'manifest.json'
        self.data = self.directory / 'height.f32'
        self.data.write_bytes(self.array.tobytes())
        self.write_manifest()

    def write_manifest(self):
        self.path.write_bytes(canonical(self.m))
        self.pin = digest(self.path.read_bytes())

    def open(self, **kwargs):
        return Snapshot(self.path, enabled=True, world='earth', manifest_sha256=self.pin, **kwargs)

    def test_earth_opt_in_only(self):
        for args in [{}, {'enabled': True}, {'enabled': True, 'world': 'nether'}, {'enabled': False, 'world': 'earth'}]:
            with self.subTest(args=args), self.assertRaises(ValueError):
                Snapshot(self.path, manifest_sha256=self.pin, **args)

    def test_requires_manifest_pin(self):
        with self.assertRaises(MissingTerrainError):
            Snapshot(self.path, enabled=True, world='earth')

    def test_changed_manifest_rejected(self):
        self.path.write_bytes(self.path.read_bytes() + b' ')
        with self.assertRaises(MissingTerrainError):
            self.open()

    def test_native_cells_and_boundary(self):
        source = self.open()
        for x, y, value in [(500000.5, 5200001.5, 100), (500001.5, 5200000.5, 103), (500000, 5200002, 100)]:
            self.assertEqual(source.sample(x, y), value)
        for x, y in [(500002, 5200001), (500001, 5200000), (499999, 5200001), (500001, 5200003)]:
            self.assertIsNone(source.sample(x, y))

    def test_outside_coverage_does_not_load_missing_data(self):
        self.data.unlink()
        self.assertIsNone(self.open().sample(1, 1))

    def test_covered_cache_miss_and_recovery(self):
        self.data.unlink()
        source = self.open()
        with self.assertRaises(MissingTerrainError):
            source.sample(500000.5, 5200001.5)
        self.data.write_bytes(self.array.tobytes())
        self.assertEqual(source.sample(500000.5, 5200001.5), 100)

    def test_corrupt_cache(self):
        self.data.write_bytes(b'X' * 16)
        with self.assertRaises(MissingTerrainError):
            self.open().sample(500000.5, 5200001.5)

    def test_truncated_cache(self):
        self.data.write_bytes(b'X')
        with self.assertRaises(MissingTerrainError):
            self.open().sample(500000.5, 5200001.5)

    def test_reject_datum_crs_version_credits_units_resolution(self):
        for key, bad in [('vertical_datum', 'WGS84'), ('horizontal_crs', 'EPSG:4326'),
                         ('id', 'unknown'), ('units', 'feet'), ('resolution_metres', 10),
                         ('credits', []), ('license', 'unknown'), ('width', 90000),
                         ('bounds_utm', [0, 0, 1, 1])]:
            original = self.m[key]
            with self.subTest(key=key):
                self.m[key] = bad
                self.write_manifest()
                with self.assertRaises(MissingTerrainError):
                    self.open()
                self.m[key] = original

    def test_wrong_cache_version(self):
        other = Path(self.temp.name) / 'unversioned'
        other.mkdir()
        path = other / 'manifest.json'
        path.write_bytes(self.path.read_bytes())
        with self.assertRaises(MissingTerrainError):
            Snapshot(path, enabled=True, world='earth', manifest_sha256=self.pin)

    def test_nodata_nonfinite_and_impossible_even_with_matching_hash(self):
        for value in [-999999, float('nan'), float('inf'), 9999]:
            with self.subTest(value=value):
                data = self.array.copy()
                data[0, 0] = value
                raw = data.tobytes()
                self.m['array_sha256'] = digest(raw)
                other = Path(self.temp.name) / (ID + '-' + digest(raw)[:16])
                other.mkdir()
                path = other / 'manifest.json'
                path.write_bytes(canonical(self.m))
                (other / 'height.f32').write_bytes(raw)
                source = Snapshot(path, enabled=True, world='earth', manifest_sha256=digest(path.read_bytes()))
                with self.assertRaises(MissingTerrainError):
                    source.sample(500000.5, 5200001.5)

    def test_nonfinite_coordinates(self):
        with self.assertRaises(ValueError):
            self.open().sample(float('nan'), 5200001)

    def test_offline_read_makes_no_network_calls(self):
        with patch('urllib.request.urlopen', side_effect=AssertionError('Network forbidden')):
            self.assertEqual(self.open().sample(500000.5, 5200001.5), 100)


class ComparisonTests(unittest.TestCase):
    def test_bilinear_plane(self):
        from compare import bilinear
        row, column = np.indices((5, 5))
        values = 100 + column * 2 + row * 3
        x = np.array([[.25, 2.75]])
        y = np.array([[1.5, 3.25]])
        np.testing.assert_allclose(bilinear(values, x, y), 100 + x*2 + y*3)

    def test_bilinear_rejects_missing_footprint(self):
        from compare import bilinear
        with self.assertRaises(ValueError):
            bilinear(np.ones((3, 3)), np.array([2.]), np.array([2.]))

    def test_native_window_memory_bound(self):
        from acquire import read_window
        from rasterio.windows import Window
        for window in [Window(0, 0, 10000, 10000), Window(0, 0, .5, 2)]:
            with self.subTest(window=window), self.assertRaises(ValueError):
                read_window(None, window)


if __name__ == '__main__':
    unittest.main(verbosity=2)
