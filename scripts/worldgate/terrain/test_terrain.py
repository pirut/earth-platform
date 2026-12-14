"""Synthetic contract tests only; these never certify terrain generation."""
import argparse
import copy
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import run


class TerrainTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.cache, self.pins, self.runtime = [self.root / p for p in ('cache', 'pins', 'runtime')]
        for p in (self.cache, self.pins, self.runtime):
            p.mkdir()
        self.catalog = self.root / 'sites.json'
        self.catalog.write_bytes((run.ROOT / 'sites.json').read_bytes())
        (self.cache / 'tile').write_bytes(b'cached-data')
        (self.runtime / 'classes').write_bytes(b'compiled-runtime-fixture')
        for s in run.sites(self.catalog):
            (self.pins / (s['id'] + '.properties')).write_text('generator=earth-v1\n')
        self.manifest = run.freeze(self.cache, self.pins, self.catalog)
        self.manifest_path = self.root / 'manifest.json'
        run.write(self.manifest_path, self.manifest)

    def probe(self):
        grid = [[100 + i, -2147483648, 'Block{minecraft:stone}'] for i in range(len(run.OFFSETS))]
        p = dict(offsets=run.OFFSETS, near=grid, far={str(k): grid for k in run.LEVELS},
                 elapsed_ms=20., sample_ms=[.8]*len(grid), heap_used_bytes=1024,
                 sources={'tiles': dict(downloads=0, failures=0, diskHits=1)})
        return dict(schema=1, mode='gate', java='synthetic-contract-test', loader='neoforge', class_sha256={k: run.digest(self.runtime/'classes') for k in ('EarthTerrainRegressionProbeTest', 'EarthGenerator', 'CubicSettings')}, producer='EarthTerrainRegressionProbeTest', seed=1234, complete=True, offline=True,
                    levels=run.LEVELS, sites=[dict(id=s['id'], pin_sha256=self.manifest['pins'][s['id']+'.properties']['sha256'],
                                                  passes=[copy.deepcopy(p), copy.deepcopy(p)]) for s in self.manifest['catalog']])

    def args(self, name='a'):
        return argparse.Namespace(cache=str(self.cache), pins=str(self.pins), catalog=str(self.catalog),
                                  manifest=str(self.manifest_path), runtime=str(self.runtime),
                                  probe_source=str(Path(run.__file__)), loader='neoforge', head='f'*40,
                                  command=['fake-jvm'], output=str(self.root / name), timeout=10)

    def fake_process(self, command, **kwargs):
        Path(kwargs['env']['EARTH_TERRAIN_OUTPUT']).write_text(json.dumps(self.probe()))
        return argparse.Namespace(returncode=0)

    def capture(self, name):
        with patch.dict(os.environ, EARTH_TERRAIN_OPT_IN='1'), patch.object(run.subprocess, 'run', side_effect=self.fake_process):
            run.capture(self.args(name))
        return self.root / name

    def test_catalog_worldwide_and_unique(self):
        rows = run.sites(self.catalog)
        self.assertEqual(64, len(rows))
        self.assertLess(min(x['lat'] for x in rows), -60)
        self.assertGreater(max(x['lat'] for x in rows), 70)
        self.assertGreater(max(x['lon'] for x in rows)-min(x['lon'] for x in rows), 300)

    def test_reject_catalog_contract_errors(self):
        base = run.sites(self.catalog)
        for mutate in (lambda a: a.pop(), lambda a: a[1].update(id=a[0]['id']),
                       lambda a: a[0].update(yaw=float('nan')), lambda a: a[0].update(id='../escape'),
                       lambda a: a[0].update(lat=81), lambda a: a[0].pop('pitch')):
            rows = copy.deepcopy(base)
            mutate(rows)
            if len(rows) == 63:  # Size is legal; separately exercise below-minimum.
                rows = rows[:49]
            self.catalog.write_text(json.dumps(rows))
            with self.assertRaises(ValueError):
                run.sites(self.catalog)

    def test_manifest_rejects_missing_extra_modified_and_markers(self):
        tile = self.cache / 'tile'
        for content in (b'changed', b''):
            tile.write_bytes(content)
            with self.assertRaises(ValueError):
                run.verify_manifest(self.manifest, self.cache, self.pins, self.catalog)
        tile.write_bytes(b'cached-data')
        tile.unlink()
        with self.assertRaises(ValueError):
            run.verify_manifest(self.manifest, self.cache, self.pins, self.catalog)
        tile.write_bytes(b'cached-data')
        for suffix in ('none', 'missing', 'tmp', 'part'):
            p = self.cache / ('degraded.'+suffix)
            p.write_bytes(b'404\n')
            with self.assertRaises(ValueError):
                run.inventory(self.cache)
            p.unlink()
        (self.cache / 'extra').write_bytes(b'extra')
        with self.assertRaises(ValueError):
            run.verify_manifest(self.manifest, self.cache, self.pins, self.catalog)

    def test_reject_symlink_and_wrong_pin_set(self):
        link = self.cache / 'link'
        link.symlink_to(self.cache / 'tile')
        with self.assertRaises(ValueError):
            run.inventory(self.cache)
        link.unlink()
        next(self.pins.iterdir()).unlink()
        with self.assertRaises(ValueError):
            run.freeze(self.cache, self.pins, self.catalog)

    def test_probe_rejects_missing_degraded_mismatched_and_nonfinite(self):
        def row(p): return p['sites'][0]
        def warm(p): return row(p)['passes'][1]
        cases = [lambda p: p.update(class_sha256={}), lambda p: p.update(java=''), lambda p: p.update(loader='unknown'), lambda p: p.update(complete=False), lambda p: p.update(offline=False),
                 lambda p: p['sites'].pop(), lambda p: row(p).update(pin_sha256='0'*64),
                 lambda p: warm(p)['near'].pop(), lambda p: warm(p)['far'].pop('8'),
                 lambda p: warm(p)['near'][0].__setitem__(0, 99),
                 lambda p: warm(p)['sources']['tiles'].update(downloads=1),
                 lambda p: warm(p)['sources']['tiles'].update(failures=1),
                 lambda p: warm(p).update(sources={}), lambda p: warm(p).update(elapsed_ms=float('nan')),
                 lambda p: warm(p).update(sample_ms=[1]), lambda p: warm(p).update(heap_used_bytes=0)]
        for mutate in cases:
            p = self.probe()
            mutate(p)
            with self.assertRaises(ValueError):
                run.validate_probe(p, self.manifest)

    def test_smoke_is_separate_from_worldwide_evidence(self):
        self.catalog.write_text(json.dumps(self.manifest['catalog'][:1]))
        with self.assertRaises(ValueError):
            run.freeze(self.cache, self.pins, self.catalog)
        self.assertEqual(1, len(run.sites(self.catalog, smoke=True)))
        p = self.probe()
        p.update(mode='smoke', sites=p['sites'][:1])
        manifest = dict(self.manifest, catalog=self.manifest['catalog'][:1])
        run.validate_probe(p, manifest, smoke=True)
        with self.assertRaises(ValueError):
            run.validate_probe(p, manifest)
        with self.assertRaises(ValueError):
            run.validate_probe(p, self.manifest)

    def test_smoke_command_validates_output_without_gate_receipt(self):
        first = self.manifest['catalog'][0]
        self.catalog.write_text(json.dumps([first]))
        for pin in self.pins.iterdir():
            if pin.name != first['id'] + '.properties':
                pin.unlink()
        def process(command, **kwargs):
            self.assertEqual('smoke', kwargs['env']['EARTH_TERRAIN_MODE'])
            p = self.probe()
            p.update(mode='smoke', sites=p['sites'][:1])
            Path(kwargs['env']['EARTH_TERRAIN_OUTPUT']).write_text(json.dumps(p))
            return argparse.Namespace(returncode=0)
        with patch.dict(os.environ, EARTH_TERRAIN_OPT_IN='1'), patch.object(run.subprocess, 'run', side_effect=process):
            result = run.smoke(self.args('smoke'))
        self.assertFalse(result['worldwide_gate'])
        self.assertTrue((self.root / 'smoke/smoke.json').is_file())
        self.assertFalse((self.root / 'smoke/receipt.json').exists())

    def test_capture_opt_in_required(self):
        with patch.dict(os.environ, {}, clear=True), self.assertRaises(ValueError):
            run.capture(self.args())

    def test_capture_skip_and_process_failure_leave_no_receipt(self):
        for i, code in enumerate((0, 1)):
            with patch.dict(os.environ, EARTH_TERRAIN_OPT_IN='1'), patch.object(run.subprocess, 'run', return_value=argparse.Namespace(returncode=code)):
                with self.assertRaises(ValueError):
                    run.capture(self.args(str(i)))
            self.assertFalse((self.root / str(i) / 'receipt.json').exists())

    def test_capture_post_run_cache_mutation_fails(self):
        def mutate(*a, **kw):
            result = self.fake_process(*a, **kw)
            (self.cache / 'tile').write_bytes(b'mutated')
            return result
        with patch.dict(os.environ, EARTH_TERRAIN_OPT_IN='1'), patch.object(run.subprocess, 'run', side_effect=mutate):
            with self.assertRaises(ValueError):
                run.capture(self.args())
        self.assertFalse((self.root / 'a' / 'receipt.json').exists())

    def test_capture_wrong_loader_fails(self):
        args = self.args()
        args.loader = 'fabric'
        with patch.dict(os.environ, EARTH_TERRAIN_OPT_IN='1'), patch.object(run.subprocess, 'run', side_effect=self.fake_process):
            with self.assertRaises(ValueError):
                run.capture(args)
        self.assertFalse((self.root / 'a' / 'receipt.json').exists())

    def test_capture_runtime_mutation_fails(self):
        def mutate(*a, **kw):
            result = self.fake_process(*a, **kw)
            (self.runtime / 'classes').write_bytes(b'mutated')
            return result
        with patch.dict(os.environ, EARTH_TERRAIN_OPT_IN='1'), patch.object(run.subprocess, 'run', side_effect=mutate):
            with self.assertRaises(ValueError):
                run.capture(self.args())
        self.assertFalse((self.root / 'a' / 'receipt.json').exists())

    def test_receipt_and_independent_exact_comparison(self):
        a, b = self.capture('a'), self.capture('b')
        args = argparse.Namespace(before=a, after=b, mode='exact')
        self.assertEqual('pass', run.compare(args)['gate'])
        args.after = a
        with self.assertRaises(ValueError):
            run.compare(args)

    def test_receipt_tamper_rejected(self):
        a = self.capture('a')
        p = a / 'probe.json'
        p.write_text(p.read_text()+' ')
        with self.assertRaises(ValueError):
            run.load_capture(a)

    def test_exact_fails_numeric_drift_and_delta_requires_review(self):
        a = self.capture('a')
        original = self.probe
        def changed():
            p = original()
            for v in p['sites'][0]['passes']:
                v['near'][0][0] += 3
            return p
        with patch.object(self, 'probe', side_effect=changed):
            b = self.capture('b')
        args = argparse.Namespace(before=a, after=b, mode='exact')
        result = run.compare(args)
        self.assertEqual('fail', result['gate'])
        self.assertEqual(3, result['sites'][0]['near']['max_abs_height_blocks'])
        args.mode = 'delta'
        self.assertEqual('review-required', run.compare(args)['gate'])

    def test_drift_is_computed_from_samples(self):
        a = [[i, 62, 'stone'] for i in range(25)]
        b = copy.deepcopy(a)
        b[0] = [30, 63, 'sand']
        d = run.drift(a, b)
        self.assertEqual(30, d['max_abs_height_blocks'])
        self.assertEqual(1, d['water_changes'])
        self.assertEqual(1, d['material_changes'])
        self.assertAlmostEqual(math_sqrt(32**2+32**2), d['argmax_shift_blocks'])


def math_sqrt(v):
    return v**.5


if __name__ == '__main__':
    unittest.main()
