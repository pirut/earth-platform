#!/usr/bin/env python3
"""Offline numeric EarthGenerator regression receipts. Python 3.9+, standard library."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import uuid

ROOT = Path(__file__).resolve().parent
SEED = 1234
LEVELS = [3, 4, 5, 6, 8]
OFFSETS = [[x, z] for z in range(-16, 17, 8) for x in range(-16, 17, 8)]


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read(path):
    return json.loads(Path(path).read_text(), parse_constant=lambda v: (_ for _ in ()).throw(ValueError(v)))


def digest(path):
    h = hashlib.sha256()
    with Path(path).open('rb') as f:
        for block in iter(lambda: f.read(1024 * 1024), b''):
            h.update(block)
    return h.hexdigest()


def canonical(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':'), allow_nan=False).encode()).hexdigest()


def write(path, value):
    # Refuse overwrite, including a prior failed run's receipt.
    with Path(path).open('x') as f:
        json.dump(value, f, sort_keys=True, indent=2, allow_nan=False)
        f.write('\n')


def sites(path, smoke=False):
    rows = read(path)
    require(isinstance(rows, list) and (len(rows) == 1 if smoke else 50 <= len(rows) <= 100),
            'smoke requires exactly one site' if smoke else 'catalog must contain 50–100 sites')
    ids = set()
    for s in rows:
        require(isinstance(s, dict), 'site must be an object')
        require(re.fullmatch(r'[a-z0-9][a-z0-9-]*', s.get('id', '')), 'unsafe site ID')
        require(s['id'] not in ids, 'duplicate site ID')
        ids.add(s['id'])
        for k, low, high in [('lat', -80, 80), ('lon', -180, 180), ('yaw', -180, 180), ('pitch', -90, 90)]:
            v = s.get(k)
            require(type(v) in (int, float) and math.isfinite(v) and low <= v <= high, 'invalid ' + k)
    return rows


def inventory(root):
    root = Path(root)
    require(root.is_dir() and not root.is_symlink(), 'missing or symlink input root')
    result = {}
    for p in sorted(root.rglob('*')):
        require(not p.is_symlink(), 'symlink input: ' + str(p))
        if p.is_dir():
            continue
        require(p.is_file(), 'non-file input')
        require(p.stat().st_size > 0, 'empty input: ' + str(p))
        require(p.suffix not in ('.none', '.missing', '.part', '.tmp'), 'missing/degraded/partial input: ' + str(p))
        result[p.relative_to(root).as_posix()] = {'sha256': digest(p), 'bytes': p.stat().st_size}
    require(result, 'empty input tree')
    return result


def freeze(cache, pins, catalog):
    rows = sites(catalog)
    pin_files = inventory(pins)
    require(set(pin_files) == {s['id'] + '.properties' for s in rows}, 'one exact saved pin file required per site')
    return {'schema': 1, 'seed': SEED, 'levels': LEVELS, 'offsets': OFFSETS,
            'catalog': rows, 'catalog_sha256': digest(catalog),
            'cache': inventory(cache), 'pins': pin_files}


def verify_manifest(m, cache, pins, catalog):
    require(m == freeze(cache, pins, catalog), 'frozen catalog, cache, pins or sampling contract changed')


def finite(v):
    return type(v) in (int, float) and math.isfinite(v)


def validate_probe(probe, manifest, smoke=False):
    require(isinstance(probe, dict), 'invalid probe document')
    require(probe.get('mode') == ('smoke' if smoke else 'gate'), 'smoke output cannot certify the worldwide gate')
    require((len(manifest['catalog']) == 1 if smoke else 50 <= len(manifest['catalog']) <= 100), 'invalid evidence site count')
    require(probe.get('loader') in ('fabric', 'neoforge'), 'missing loader provider identity')
    classes = probe.get('class_sha256', {})
    require(set(classes) == {'EarthTerrainRegressionProbeTest', 'EarthGenerator', 'CubicSettings'}, 'missing loaded class hashes')
    require(all(isinstance(v, str) and re.fullmatch('[0-9a-f]{64}', v) for v in classes.values()), 'invalid class hashes')
    require(isinstance(probe.get('java'), str) and probe['java'], 'missing Java runtime identity')
    require(probe.get('schema') == 1 and probe.get('seed') == SEED, 'invalid probe header')
    require(probe.get('producer') == 'EarthTerrainRegressionProbeTest', 'not real generator probe output')
    require(probe.get('complete') is True and probe.get('offline') is True, 'incomplete or online probe')
    require(probe.get('levels') == LEVELS, 'far level mismatch')
    rows = probe.get('sites')
    require(isinstance(rows, list) and len(rows) == len(manifest['catalog']), 'incomplete site output')
    for expected, row in zip(manifest['catalog'], rows):
        require(row.get('id') == expected['id'], 'site order/identity mismatch')
        require(row.get('pin_sha256') == manifest['pins'][row['id'] + '.properties']['sha256'], 'pin mismatch')
        require(len(row.get('passes', [])) == 2, 'cold/warm passes required')
        for p in row['passes']:
            require(p.get('offsets') == OFFSETS, 'sampling offsets mismatch')
            require(len(p.get('near', [])) == len(OFFSETS), 'incomplete near grid')
            require(set(p.get('far', {})) == set(map(str, LEVELS)), 'incomplete far levels')
            for grid in [p['near']] + list(p['far'].values()):
                require(len(grid) == len(OFFSETS), 'incomplete grid')
                for cell in grid:
                    require(isinstance(cell, list) and len(cell) == 3, 'invalid cell')
                    require(all(type(x) is int for x in cell[:2]) and isinstance(cell[2], str) and cell[2], 'invalid height/water/material')
            require(finite(p.get('elapsed_ms')) and p['elapsed_ms'] >= 0, 'invalid latency')
            require(finite(p.get('heap_used_bytes')) and p['heap_used_bytes'] > 0, 'invalid heap observation')
            require(len(p.get('sample_ms', [])) == len(OFFSETS), 'missing latency samples')
            require(all(finite(x) and x >= 0 for x in p['sample_ms']), 'invalid sample latency')
            require(isinstance(p.get('sources'), dict) and p['sources'], 'source counters missing')
            for counters in p['sources'].values():
                require('failures' in counters and 'downloads' in counters, 'unmeasured source health')
                require(all(type(x) is int and x >= 0 for x in counters.values()), 'invalid source counters')
                require(counters['failures'] == counters['downloads'] == counters.get('inFlight', 0) == 0,
                        'source failed, transferred bytes or has pending work')
        require(numeric(row['passes'][0]) == numeric(row['passes'][1]), 'cold/warm numeric mismatch')
    return probe


def numeric(p):
    return {'near': p['near'], 'far': p['far'], 'offsets': p['offsets']}


def percentile(values, q=.95):
    a = sorted(values)
    return a[max(0, math.ceil(q * len(a)) - 1)]


def drift(a, b):
    heights = [y[0] - x[0] for x, y in zip(a, b)]
    ai = max(range(len(a)), key=lambda i: a[i][0])
    bi = max(range(len(b)), key=lambda i: b[i][0])
    # Argmax displacement is a diagnostic ridge proxy, not feature registration.
    return {'max_abs_height_blocks': max(map(abs, heights)),
            'mean_abs_height_blocks': sum(map(abs, heights)) / len(heights),
            'height_changes': sum(x != 0 for x in heights),
            'water_changes': sum(x[1] != y[1] for x, y in zip(a, b)),
            'material_changes': sum(x[2] != y[2] for x, y in zip(a, b)),
            'argmax_shift_blocks': math.dist(OFFSETS[ai], OFFSETS[bi])}


def measurements(probe):
    result = []
    for row in probe['sites']:
        cold, warm = row['passes']
        result.append({'id': row['id'], 'fingerprint': canonical(numeric(cold)),
                       'near_far': {k: drift(cold['near'], v) for k, v in cold['far'].items()},
                       'cold_ms': cold['elapsed_ms'], 'warm_ms': warm['elapsed_ms'],
                       'cold_p95_ms': percentile(cold['sample_ms']), 'warm_p95_ms': percentile(warm['sample_ms']),
                       'heap_used_bytes': max(cold['heap_used_bytes'], warm['heap_used_bytes']),
                       'sources': [p['sources'] for p in row['passes']]})
    return result


def cache_costs(files):
    costs = {}
    for name, item in files.items():
        source = name.split('/', 1)[0] if '/' in name else '(root)'
        bucket = costs.setdefault(source, {'files': 0, 'bytes': 0})
        bucket['files'] += 1
        bucket['bytes'] += item['bytes']
    return costs


def capture(args):
    require(os.environ.get('EARTH_TERRAIN_OPT_IN') == '1', 'set EARTH_TERRAIN_OPT_IN=1')
    m = read(args.manifest)
    verify_manifest(m, args.cache, args.pins, args.catalog)
    require(args.loader in ('neoforge', 'fabric'), 'loader must identify actual runtime')
    require(re.fullmatch('[0-9a-f]{40}', args.head), 'full engine commit SHA required')
    require(args.command and args.command[0] != '--', 'provide a JVM/test command after --')
    runtime = inventory(args.runtime)
    probe_source_hash = digest(args.probe_source)
    runner_hash = digest(__file__)
    output = Path(args.output).resolve()
    output.mkdir(parents=True, exist_ok=False)
    env = os.environ.copy()
    with tempfile.TemporaryDirectory(prefix='earth-terrain-') as work:
        raw = Path(work) / 'probe.json'
        env.update(EARTH_TERRAIN_OPT_IN='1', EARTH_TERRAIN_CATALOG=str(Path(args.catalog).resolve()),
                   EARTH_TERRAIN_CACHE=str(Path(args.cache).resolve()), EARTH_TERRAIN_PINS=str(Path(args.pins).resolve()),
                   EARTH_TERRAIN_OUTPUT=str(raw), EARTH_TERRAIN_WORK=work, EARTH_TERRAIN_MODE='gate')
        started = time.monotonic()
        with (output / 'process.log').open('x') as log:
            completed = subprocess.run(args.command, env=env, stdout=log, stderr=subprocess.STDOUT, timeout=args.timeout)
        require(completed.returncode == 0, 'probe command failed; inspect process.log')
        require(raw.is_file(), 'probe emitted no output (skipped test is not evidence)')
        probe = validate_probe(read(raw), m)
        require(probe['loader'] == args.loader, 'declared loader does not match probe classpath')
        require(set(probe['class_sha256'].values()) <= {v['sha256'] for v in runtime.values()},
                'runtime bundle must include the actual loaded probe, generator and settings .class files')
        verify_manifest(m, args.cache, args.pins, args.catalog)
        require(runtime == inventory(args.runtime), 'runtime artifacts changed during run')
        require(probe_source_hash == digest(args.probe_source) and runner_hash == digest(__file__), 'probe/runner source changed during run')
        write(output / 'probe.json', probe)
        receipt = {'schema': 1, 'complete': True, 'run_id': str(uuid.uuid4()), 'loader': args.loader,
                   'engine_head': args.head, 'manifest': m, 'runtime': runtime,
                   'probe_source_sha256': probe_source_hash, 'runner_sha256': runner_hash,
                   'probe_sha256': digest(output / 'probe.json'), 'command': args.command,
                   'wall_seconds': time.monotonic() - started,
                   'source_cost': {'offline_transfer_bytes': 0, 'cache_bytes': sum(x['bytes'] for x in m['cache'].values()),
                                   'cache_files': len(m['cache']), 'cache_by_namespace': cache_costs(m['cache']), 'cold_definition': 'fresh source objects; populated disk cache'},
                   'measurements': measurements(probe)}
        write(output / 'receipt.json', receipt)
    return {'complete': True, 'receipt': str(output / 'receipt.json')}


def smoke(args):
    """Exercise one real cached location, without issuing a worldwide gate receipt."""
    require(os.environ.get('EARTH_TERRAIN_OPT_IN') == '1', 'set EARTH_TERRAIN_OPT_IN=1')
    rows = sites(args.catalog, smoke=True)
    pins = inventory(args.pins)
    require(set(pins) == {rows[0]['id'] + '.properties'}, 'one exact saved pin file required')
    require(Path(args.cache).is_dir(), 'missing cache directory')
    require(args.command, 'provide a JVM/test command after --')
    output = Path(args.output).resolve()
    output.mkdir(parents=True, exist_ok=False)
    with tempfile.TemporaryDirectory(prefix='earth-terrain-smoke-') as work:
        raw = Path(work) / 'probe.json'
        env = os.environ.copy()
        env.update(EARTH_TERRAIN_OPT_IN='1', EARTH_TERRAIN_MODE='smoke',
                   EARTH_TERRAIN_CATALOG=str(Path(args.catalog).resolve()),
                   EARTH_TERRAIN_CACHE=str(Path(args.cache).resolve()),
                   EARTH_TERRAIN_PINS=str(Path(args.pins).resolve()),
                   EARTH_TERRAIN_OUTPUT=str(raw), EARTH_TERRAIN_WORK=work)
        with (output / 'process.log').open('x') as log:
            result = subprocess.run(args.command, env=env, stdout=log, stderr=subprocess.STDOUT, timeout=args.timeout)
        require(result.returncode == 0, 'smoke command failed; inspect process.log')
        require(raw.is_file(), 'probe emitted no output (skipped test is not evidence)')
        probe = validate_probe(read(raw), {'catalog': rows, 'pins': pins}, smoke=True)
        require(pins == inventory(args.pins), 'pins changed during smoke run')
        write(output / 'smoke.json', probe)
    return {'complete': True, 'mode': 'smoke', 'worldwide_gate': False,
            'probe': str(output / 'smoke.json')}


def load_capture(path):
    path = Path(path)
    r, p = read(path / 'receipt.json'), read(path / 'probe.json')
    require(r.get('schema') == 1 and r.get('complete') is True, 'invalid receipt')
    require(r.get('probe_sha256') == digest(path / 'probe.json'), 'modified probe output')
    validate_probe(p, r['manifest'])
    require(p['loader'] == r['loader'], 'receipt loader mismatch')
    require(set(p['class_sha256'].values()) <= {v['sha256'] for v in r['runtime'].values()}, 'runtime class hash mismatch')
    require(r.get('measurements') == measurements(p), 'modified measurements')
    require(r.get('runtime') and r.get('probe_source_sha256') and r.get('runner_sha256'), 'missing provenance')
    return r, p


def compare(args):
    a, ap = load_capture(args.before)
    b, bp = load_capture(args.after)
    require(a['run_id'] != b['run_id'], 'independent runs required')
    require(ap['java'] == bp['java'], 'Java runtime mismatch')
    require(ap['class_sha256']['EarthTerrainRegressionProbeTest'] == bp['class_sha256']['EarthTerrainRegressionProbeTest'], 'loaded probe bytecode mismatch')
    for key in ('probe_source_sha256', 'runner_sha256'):
        require(a[key] == b[key], 'probe/runner revision mismatch')
    for key in ('catalog', 'catalog_sha256', 'seed', 'levels', 'offsets'):
        require(a['manifest'][key] == b['manifest'][key], 'sampling contract mismatch')
    if args.mode == 'exact':
        require(a['manifest'] == b['manifest'], 'old-pin exact comparison requires identical inputs')
    else:
        require(a['loader'] == b['loader'], 'delta review compares one loader at a time')
    result = []
    equal = True
    for x, y in zip(ap['sites'], bp['sites']):
        old, new = x['passes'][0], y['passes'][0]
        same = numeric(old) == numeric(new)
        equal &= same
        result.append({'id': x['id'], 'equal': same, 'near': drift(old['near'], new['near']),
                       'far': {k: drift(old['far'][k], new['far'][k]) for k in old['far']},
                       'cold_p95_ms': [percentile(old['sample_ms']), percentile(new['sample_ms'])],
                       'warm_p95_ms': [percentile(x['passes'][1]['sample_ms']), percentile(y['passes'][1]['sample_ms'])]})
    return {'gate': ('pass' if equal else 'fail') if args.mode == 'exact' else 'review-required',
            'scope': 'sampled ground, water and surface material; not saved cubes, vegetation or renderer certification',
            'mode': args.mode, 'sites': result}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='action', required=True)
    s = sub.add_parser('smoke', help='one real cached site; never worldwide evidence')
    for name in ('cache', 'pins', 'catalog', 'output'):
        s.add_argument('--' + name, required=True)
    s.add_argument('--timeout', type=int, default=7200)
    s.add_argument('command', nargs=argparse.REMAINDER)
    f = sub.add_parser('freeze')
    for name in ('cache', 'pins', 'catalog', 'output'):
        f.add_argument('--' + name, required=True)
    c = sub.add_parser('capture')
    for name in ('cache', 'pins', 'manifest', 'runtime', 'probe-source', 'loader', 'head', 'output'):
        c.add_argument('--' + name, required=True)
    c.add_argument('--catalog', default=str(ROOT / 'sites.json'))
    c.add_argument('--timeout', type=int, default=7200)
    c.add_argument('command', nargs=argparse.REMAINDER)
    d = sub.add_parser('compare')
    d.add_argument('before')
    d.add_argument('after')
    d.add_argument('--mode', choices=['exact', 'delta'], default='exact')
    args = parser.parse_args(argv)
    try:
        if args.action == 'freeze':
            write(args.output, freeze(args.cache, args.pins, args.catalog))
            result = {'complete': True, 'manifest': args.output}
        elif args.action in ('capture', 'smoke'):
            if args.command[:1] == ['--']:
                args.command.pop(0)
            result = smoke(args) if args.action == 'smoke' else capture(args)
        else:
            result = compare(args)
        print(json.dumps(result, sort_keys=True, allow_nan=False))
        return 0 if result.get('gate', 'pass') == 'pass' else 1
    except (ValueError, OSError, KeyError, TypeError, subprocess.TimeoutExpired) as e:
        print(json.dumps({'gate': 'fail', 'error': str(e)}))
        return 2


if __name__ == '__main__':
    sys.exit(main())
