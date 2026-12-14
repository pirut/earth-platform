#!/usr/bin/env python3
"""Matched client captures of a disposable Earth test instance. Python 3.9+, Pillow. See README.md."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile

from PIL import Image, ImageChops, ImageDraw

HERE = Path(__file__).resolve().parent
SEED, WIDTH, HEIGHT, STABLE_FRAMES, ALTITUDE = 1234, 1920, 1080, 60, 60
THRESHOLD, MAX_DIFFERENT, MIN_MASK = 8, 0.01, 0.25
MIN_SITES, MAX_SITES = 50, 100
SHADERS, LOADERS = ('off', 'photon'), ('fabric', 'neoforge')
PHOTON = ('photon_v1.3b.zip', '120897768eaa8cb1f14a3e98f88dff009ae3204ee3b96904a4fe8586edfc1ead')
MODS = {
    'neoforge': ('60d5f8bf52f25e9986440f4a4270a6bd986d9cff994510e1108ac1547063b314',
                 'dc2838d5538db39414171fe86586ab89d1a30d2fd97f59229cc44cf3777f569d'),
    'fabric': ('0ceb694040b4628bf3fa02286cfe5f0db833195669ab07f8caa4001359763eff',
               '3d43c14985a4deb19c654aad3393b454cf57e1ebcbba86c4ae6a98dfc60eca2d'),
}
PROBE_CLASS = 'io/earthplatform/minecraft/cubic/client/EarthCapture.class'
PINS = 'dimensions/earthplatform/cubic/generator.properties'
USER_PROFILES = {'.minecraft', 'modrinthapp', 'com.modrinth.theseus', 'prismlauncher', 'multimc',
                 'curseforge', 'gdlauncher', 'atlauncher'}
OPTIONS = ('version:3955\nfullscreen:false\npauseOnLostFocus:false\nonboardAccessibility:false\n'
           'skipMultiplayerWarning:true\nrenderDistance:12\nsimulationDistance:5\nenableVsync:false\n'
           'maxFps:60\nguiScale:2\nfovEffectScale:0.0\nbobView:false\nrenderClouds:"false"\n')


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read(path):
    return json.loads(Path(path).read_text())


def write(path, value):
    with Path(path).open('x') as f:
        json.dump(value, f, sort_keys=True, indent=2, allow_nan=False)
        f.write('\n')


def digest(path):
    h = hashlib.sha256()
    with Path(path).open('rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            h.update(block)
    return h.hexdigest()


def inventory(root):
    root = Path(root)
    require(root.is_dir() and not root.is_symlink(), 'missing input directory: ' + str(root))
    result = {}
    for p in sorted(root.rglob('*')):
        require(not p.is_symlink(), 'symlink input: ' + str(p))
        if p.is_file() and p.name != 'session.lock':
            result[p.relative_to(root).as_posix()] = digest(p)
    require(result, 'empty input directory: ' + str(root))
    return result


def sites(path):
    rows = read(path)
    require(isinstance(rows, list) and MIN_SITES <= len(rows) <= MAX_SITES,
            f'need {MIN_SITES} to {MAX_SITES} sites')
    seen = set()
    for row in rows:
        require(isinstance(row, dict) and re.fullmatch(r'[a-z0-9][a-z0-9-]*', str(row.get('id', ''))), 'unsafe site id')
        require(row['id'] not in seen, 'duplicate site id')
        seen.add(row['id'])
        for key, limit in (('lat', 80), ('lon', 180), ('yaw', 180), ('pitch', 90)):
            value = row.get(key)
            require(type(value) in (int, float) and math.isfinite(value) and abs(value) <= limit,
                    f'invalid {key} at {row["id"]}')
    return [{k: row[k] for k in ('id', 'lat', 'lon', 'yaw', 'pitch')} for row in rows]


def disposable(path):
    path = Path(path).resolve()
    parts = {part.lower() for part in path.parts}
    require(not parts & USER_PROFILES and 'application support/minecraft' not in path.as_posix().lower(),
            'output is inside a launcher or user profile: ' + str(path))
    return path


def check_mods(mods, loader):
    files = inventory(mods)
    iris, sodium = MODS[loader]
    require(iris in files.values() and sodium in files.values(), 'mods lack the pinned Iris and Sodium jars')
    probed = []
    for name in files:
        if name.endswith('.jar'):
            with zipfile.ZipFile(Path(mods) / name) as jar:
                if PROBE_CLASS in jar.namelist():
                    probed.append(name)
    require(len(probed) == 1, 'mods need exactly one Earth test jar containing the capture probe')
    # Every other jar must be identical between the two sides of a comparison.
    return {k: v for k, v in files.items() if k != probed[0]}, files[probed[0]]


def load_run(path):
    path = Path(path)
    run = read(path / 'run.json')
    require(run.get('schema') == 1 and run.get('complete') is True, 'incomplete run: ' + str(path))
    ids = [s['id'] for s in run['sites']]
    require([s['id'] for s in run['probe']['shots']] == ids, 'missing frames: ' + str(path))
    for site in ids:
        frame = path / 'frames' / (site + '.png')
        require(frame.is_file() and digest(frame) == run['frames'].get(site), 'missing or modified frame: ' + site)
    return run


def mask_coverage(path):
    with Image.open(path) as image:
        require(image.size == (WIDTH, HEIGHT), 'mask must be 1920x1080: ' + str(path))
        mask = image.convert('L').point(lambda v: 255 if v > 127 else 0)
    fraction = mask.histogram()[255] / (WIDTH * HEIGHT)
    require(fraction >= MIN_MASK, f'mask compares under {MIN_MASK:.0%} of the frame: {path}')
    return mask


def freeze_masks(before, masks, output):
    run = load_run(before)
    masks = Path(masks).resolve()
    entries = {}
    for site in run['sites']:
        path = masks / (site['id'] + '.png')
        require(path.is_file(), 'missing mask: ' + site['id'])
        mask_coverage(path)
        entries[site['id']] = digest(path)
    write(output, {'schema': 1, 'before_sha256': digest(Path(before) / 'run.json'), 'shader': run['shader'],
                   'loader': run['loader'], 'directory': str(masks), 'masks': entries})


def check_masks(manifest, before):
    m = read(manifest)
    run = load_run(before)
    require(m.get('before_sha256') == digest(Path(before) / 'run.json'), 'masks were frozen for another before run')
    require(set(m['masks']) == {s['id'] for s in run['sites']}, 'mask set differs from sites')
    for site, sha in m['masks'].items():
        path = Path(m['directory']) / (site + '.png')
        require(path.is_file() and digest(path) == sha, 'mask changed after freezing: ' + site)
    return m


def capture(args):
    require(os.environ.get('EARTH_CAPTURE_OPT_IN') == '1', 'set EARTH_CAPTURE_OPT_IN=1')
    require(re.fullmatch('[0-9a-f]{40}', args.head), 'full commit SHA required')
    require(any('{game}' in part for part in args.command), 'launch command must use the {game} directory')
    rows = sites(args.sites)
    require(bool(args.before) == bool(args.masks), 'the after run needs both --before and --masks')
    cameras = rows
    if args.before:
        before = load_run(args.before)
        check_masks(args.masks, args.before)
        require(before['sites'] == rows, 'site catalog differs from the before run')
        cameras = [dict(row, x=s['x'], y=s['y'], z=s['z']) for row, s in zip(rows, before['probe']['shots'])]
    world = Path(args.world)
    require((world / 'level.dat').is_file(), 'template world has no level.dat')
    require(Path(args.photon).is_file() and digest(args.photon) == PHOTON[1], 'not stock Photon v1.3b')
    mods, probe_jar = check_mods(args.mods, args.loader)
    world_files = inventory(world)
    cache_files = inventory(args.cache)

    output = disposable(args.output)
    output.mkdir(mode=0o700, parents=True, exist_ok=False)
    game, frames = output / 'instance', output / 'frames'
    frames.mkdir()
    (game / 'config').mkdir(parents=True)
    (game / 'shaderpacks').mkdir()
    shutil.copytree(world, game / 'saves/Capture', ignore=shutil.ignore_patterns('session.lock'))
    shutil.copytree(args.cache, game / 'earthplatform/cache')
    shutil.copytree(args.mods, game / 'mods')
    shutil.copyfile(args.photon, game / 'shaderpacks' / PHOTON[0])
    (game / 'options.txt').write_text(OPTIONS)
    enabled = 'true' if args.shader == 'photon' else 'false'
    (game / 'config/iris.properties').write_text(f'shaderPack={PHOTON[0]}\nenableShaders={enabled}\n')
    write(output / 'request.json', {
        'seed': SEED, 'width': WIDTH, 'height': HEIGHT, 'stable_frames': STABLE_FRAMES, 'altitude': ALTITUDE,
        'timeout_seconds': args.site_timeout, 'shader': args.shader, 'output': str(frames), 'sites': cameras})
    env = dict(os.environ, EARTH_CAPTURE_REQUEST=str(output / 'request.json'),
               JAVA_TOOL_OPTIONS=(os.environ.get('JAVA_TOOL_OPTIONS', '') + ' -Dearthplatform.earth.offline=true').strip())
    command = [part.replace('{game}', str(game)) for part in args.command]
    with (output / 'process.log').open('x') as log:
        code = subprocess.run(command, env=env, stdout=log, stderr=subprocess.STDOUT, timeout=args.timeout).returncode
    require(code == 0, 'launch failed; see process.log')
    require(not (output / 'failure.json').exists(), 'probe failed; see failure.json')
    require((frames / 'probe.json').is_file(), 'the game wrote no receipt, so there is no evidence')
    logs = [output / 'process.log'] + sorted((game / 'logs').glob('*.log'))
    for log in logs:
        require('MissingTerrainException' not in log.read_text(errors='replace'), 'missing terrain data: ' + str(log))

    probe = read(frames / 'probe.json')
    require(probe.get('schema') == 1 and probe.get('complete') is True and probe.get('offline') is True,
            'incomplete or online capture')
    require((probe.get('loader'), probe.get('shader'), probe.get('seed'), probe.get('width'), probe.get('height'))
            == (args.loader, args.shader, SEED, WIDTH, HEIGHT), 'runtime differs from the request')
    require(probe.get('gpu') and probe.get('gl_version'), 'GPU not recorded')
    shots = probe.get('shots', [])
    require([s.get('id') for s in shots] == [r['id'] for r in rows], 'not every site was captured')
    hashes = {}
    for shot, camera in zip(shots, cameras):
        require(shot['day_time'] == 6000 and shot['raining'] is False and shot['stable_frames'] >= STABLE_FRAMES,
                'capture conditions not met: ' + shot['id'])
        require(all(shot[k] == camera[k] for k in ('x', 'y', 'z') if k in camera), 'camera moved: ' + shot['id'])
        path = frames / (shot['id'] + '.png')
        require(path.is_file(), 'missing frame: ' + shot['id'])
        with Image.open(path) as image:
            require(image.size == (WIDTH, HEIGHT), 'wrong frame size: ' + shot['id'])
            require(any(low != high for low, high in image.convert('RGB').getextrema()), 'blank frame: ' + shot['id'])
        hashes[shot['id']] = digest(path)

    require(digest(game / 'shaderpacks' / PHOTON[0]) == PHOTON[1], 'shader pack changed')
    require(not list((game / 'shaderpacks').glob('*.txt')), 'shader options were edited')
    require(f'enableShaders={enabled}' in (game / 'config/iris.properties').read_text(), 'shader setting changed')
    require(all((game / 'earthplatform/cache' / k).is_file() and digest(game / 'earthplatform/cache' / k) == v
                for k, v in cache_files.items()), 'cached source data changed')
    require(inventory(args.cache) == cache_files and inventory(world) == world_files, 'inputs changed during the run')
    write(output / 'run.json', {
        'schema': 1, 'complete': True, 'loader': args.loader, 'shader': args.shader, 'head': args.head,
        'sites': rows, 'probe': probe, 'frames': hashes, 'probe_jar_sha256': probe_jar, 'mods': mods,
        'world': {k: v for k, v in world_files.items() if k != PINS}, 'pins_sha256': world_files.get(PINS),
        'cache': cache_files, 'runner_sha256': digest(__file__),
        'probe_source_sha256': digest(HERE / 'EarthCapture.java'),
        'masks_sha256': digest(args.masks) if args.masks else None, 'command': command})


def sheet(path, before, after, different, mask, title, labels):
    size = (640, 360)
    marked = after.copy()
    marked.paste((110, 110, 110), mask=ImageChops.invert(mask).point(lambda v: v // 2))
    marked.paste((255, 0, 255), mask=different)
    out = Image.new('RGB', (size[0] * 3, size[1] + 40), (20, 20, 20))
    draw = ImageDraw.Draw(out)
    draw.text((8, 4), title, fill=(255, 255, 255))
    for i, (image, label) in enumerate(zip((before, after, marked), labels)):
        draw.text((i * size[0] + 8, 22), label, fill=(255, 255, 255))
        out.paste(image.resize(size), (i * size[0], 40))
    out.save(path)


def compare(before_dir, after_dir, masks, output, review=None):
    a, b = load_run(before_dir), load_run(after_dir)
    manifest = check_masks(masks, before_dir)
    require(b['masks_sha256'] == digest(masks), 'after run was not captured with these frozen masks')
    for key in ('loader', 'shader', 'sites', 'mods', 'world', 'cache', 'runner_sha256', 'probe_source_sha256'):
        require(a[key] == b[key], 'unmatched ' + key)
    for key in ('gpu', 'gl_version'):
        require(a['probe'][key] == b['probe'][key], 'unmatched ' + key)
    cameras = [[(s['x'], s['y'], s['z'], s['yaw'], s['pitch']) for s in r['probe']['shots']] for r in (a, b)]
    require(cameras[0] == cameras[1], 'unmatched cameras')
    output = Path(output)
    output.mkdir(parents=True, exist_ok=False)
    results = []
    for site in a['sites']:
        name = site['id'] + '.png'
        with Image.open(Path(before_dir) / 'frames' / name) as x, Image.open(Path(after_dir) / 'frames' / name) as y:
            old, new = x.convert('RGB'), y.convert('RGB')
        mask = mask_coverage(Path(manifest['directory']) / name)
        r, g, blue = ImageChops.difference(old, new).split()
        worst = ImageChops.lighter(ImageChops.lighter(r, g), blue)
        different = ImageChops.multiply(worst.point(lambda v: 255 if v > THRESHOLD else 0), mask)
        fraction = different.histogram()[255] / mask.histogram()[255]
        title = (f'{site["id"]}  {a["loader"]}  shaders {a["shader"]}  '
                 f'{fraction:.3%} of unchanged region differs')
        sheet(output / name, old, new, different, mask, title,
              ('BEFORE ' + a['head'][:8], 'AFTER ' + b['head'][:8], 'DIFF (magenta), excluded area dimmed'))
        results.append({'id': site['id'], 'fraction': fraction, 'pass': fraction <= MAX_DIFFERENT,
                        'sheet_sha256': digest(output / name)})
    gate = 'review-required'
    if not all(r['pass'] for r in results):
        gate = 'fail'
    elif review:
        seen = read(review)
        require(seen.get('reviewer') and seen.get('holes') is False and seen.get('seams') is False
                and seen.get('images') == {r['id']: r['sheet_sha256'] for r in results},
                'review must name a reviewer, find no holes or seams and cover these exact images')
        gate = 'pass'
    report = {'schema': 1, 'gate': gate, 'loader': a['loader'], 'shader': a['shader'], 'heads': [a['head'], b['head']],
              'sites_sha256': hashlib.sha256(json.dumps(a['sites'], sort_keys=True).encode()).hexdigest(),
              'results': results}
    write(output / 'compare.json', report)
    return report


def verdict(paths):
    reports = [read(p) for p in paths]
    require(sorted((r['loader'], r['shader']) for r in reports) == [(l, s) for l in LOADERS for s in SHADERS],
            'need one comparison for each loader and shader state')
    require(all(r['gate'] == 'pass' for r in reports), 'a comparison has not passed')
    require(len({(tuple(r['heads']), r['sites_sha256']) for r in reports}) == 1, 'comparisons use different builds or sites')
    return {'gate': 'pass'}


def install(checkout):
    checkout = Path(checkout).resolve()
    require((checkout / '.git').is_file(), 'use a disposable linked worktree')
    client = checkout / 'minecraft/src/main/java/io/earthplatform/minecraft/cubic/client'
    hook = client / 'PerformanceDiagnostics.java'
    marker = 'public static void frame() {\n'
    text = hook.read_text()
    require(text.count(marker) == 1 and 'EarthCapture' not in text, 'frame hook not found or already installed')
    require(not (client / 'EarthCapture.java').exists(), 'probe already installed')
    shutil.copyfile(HERE / 'EarthCapture.java', client / 'EarthCapture.java')
    hook.write_text(text.replace(marker, marker + '        EarthCapture.frame();\n'))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='action', required=True)
    sub.add_parser('install').add_argument('checkout')
    c = sub.add_parser('capture')
    for name in ('world', 'cache', 'mods', 'photon', 'sites', 'head', 'output'):
        c.add_argument('--' + name, required=True)
    c.add_argument('--loader', required=True, choices=LOADERS)
    c.add_argument('--shader', required=True, choices=SHADERS)
    c.add_argument('--before')
    c.add_argument('--masks')
    c.add_argument('--site-timeout', type=int, default=600)
    c.add_argument('--timeout', type=int, default=28800)
    c.add_argument('command', nargs=argparse.REMAINDER)
    f = sub.add_parser('freeze-masks')
    for name in ('before', 'masks', 'output'):
        f.add_argument(name)
    d = sub.add_parser('compare')
    for name in ('before', 'after', 'masks', 'output'):
        d.add_argument(name)
    d.add_argument('--review')
    sub.add_parser('verdict').add_argument('reports', nargs='+')
    args = parser.parse_args(argv)
    try:
        result = {'complete': True}
        if args.action == 'install':
            install(args.checkout)
        elif args.action == 'capture':
            if args.command[:1] == ['--']:
                args.command.pop(0)
            capture(args)
        elif args.action == 'freeze-masks':
            freeze_masks(args.before, args.masks, args.output)
        elif args.action == 'compare':
            report = compare(args.before, args.after, args.masks, args.output, args.review)
            result = {'gate': report['gate'], 'report': str(Path(args.output) / 'compare.json')}
        else:
            result = verdict(args.reports)
        print(json.dumps(result, sort_keys=True))
        return 0 if result.get('gate', 'pass') == 'pass' else 1
    except (ValueError, OSError, KeyError, TypeError, zipfile.BadZipFile, subprocess.TimeoutExpired) as error:
        print(json.dumps({'gate': 'fail', 'error': str(error)}))
        return 2


if __name__ == '__main__':
    sys.exit(main())
