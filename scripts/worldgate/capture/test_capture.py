"""Offline tests: a stand-in launcher plays the game's part. No client is started and no real frame is made."""
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock
import zipfile

from PIL import Image, ImageDraw

sys.path.insert(0, str(Path(__file__).resolve().parent))
import run

FAKE_GAME = r'''
import json, os, sys
from pathlib import Path
from PIL import Image, ImageDraw
mode, game, loader = sys.argv[1], Path(sys.argv[2]), sys.argv[3]
request = json.loads(Path(os.environ["EARTH_CAPTURE_REQUEST"]).read_text())
out = Path(request["output"])
if mode == "silent": sys.exit(0)
shots = []
for site in request["sites"]:
    image = Image.new("RGB", (1920, 1080), (90, 140, 200))
    ImageDraw.Draw(image).rectangle((0, 600, 1919, 1079), fill=(120, 200, 90) if mode == "changed" else (80, 120, 60))
    image.save(out / (site["id"] + ".png"))
    shots.append(dict(id=site["id"], file=site["id"] + ".png", x=site.get("x", 1.5), y=site.get("y", 90),
                      z=site.get("z", 2.5), yaw=site["yaw"], pitch=site["pitch"], day_time=6000,
                      stable_frames=12 if mode == "unsettled" else 60, raining=False))
if mode == "terrain": print("MissingTerrainException: tile")
if mode == "edit": (game / "shaderpacks/photon_v1.3b.zip.txt").write_text("x=1")
(out / "probe.json").write_text(json.dumps(dict(schema=1, complete=True, offline=True, loader=loader,
    shader=request["shader"], seed=1234, width=1920, height=1080, gpu="gpu", gl_version="4.1", shots=shots)))
'''


def sha(data):
    return hashlib.sha256(data).hexdigest()


class CaptureTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = root = Path(temp.name)
        for name in ('world', 'cache', 'mods', 'masks'):
            (root / name).mkdir()
        (root / 'world/level.dat').write_bytes(b'level')
        (root / 'cache/tile').write_bytes(b'tile')
        for name, entry in (('iris', 'iris'), ('sodium', 'sodium'), ('earth', run.PROBE_CLASS)):
            with zipfile.ZipFile(root / f'mods/{name}.jar', 'w') as jar:
                jar.writestr(entry, b'x')
        jars = tuple(run.digest(root / f'mods/{n}.jar') for n in ('iris', 'sodium'))
        (root / 'photon.zip').write_bytes(b'photon')
        (root / 'game.py').write_text(FAKE_GAME)
        (root / 'sites.json').write_text(json.dumps([dict(id='alps', lat=46, lon=7, yaw=0, pitch=10)]))
        mask = Image.new('L', (1920, 1080), 255)
        mask.save(root / 'masks/alps.png')
        pins = dict(neoforge=jars, fabric=jars)
        for patch in (mock.patch.object(run, 'MIN_SITES', 1), mock.patch.object(run, 'MODS', pins),
                      mock.patch.object(run, 'PHOTON', ('photon_v1.3b.zip', sha(b'photon'))),
                      mock.patch.dict(os.environ, EARTH_CAPTURE_OPT_IN='1')):
            patch.start()
            self.addCleanup(patch.stop)

    def capture(self, name, mode='same', after=False, loader='neoforge', shader='off'):
        r = self.root
        args = ['capture', '--loader', loader, '--shader', shader, '--head', ('b' if after else 'a') * 40,
                '--output', str(r / name)]
        for key, file in (('world', 'world'), ('cache', 'cache'), ('mods', 'mods'), ('photon', 'photon.zip'),
                          ('sites', 'sites.json')):
            args += ['--' + key, str(r / file)]
        if after:
            args += ['--before', str(r / f'before-{loader}-{shader}'), '--masks', str(r / f'{loader}-{shader}.json')]
        return run.main(args + ['--', sys.executable, str(r / 'game.py'), mode, '{game}', loader])

    def pair(self, mode='same', loader='neoforge', shader='off'):
        r, tag = self.root, f'{loader}-{shader}'
        self.assertEqual(0, self.capture('before-' + tag, loader=loader, shader=shader))
        run.freeze_masks(r / ('before-' + tag), r / 'masks', r / (tag + '.json'))
        self.assertEqual(0, self.capture('after-' + tag, mode, True, loader, shader))
        return [r / ('before-' + tag), r / ('after-' + tag), r / (tag + '.json'), r / ('diff-' + tag)]

    def review(self, report, **extra):
        path = self.root / f'review-{report["loader"]}-{report["shader"]}.json'
        path.write_text(json.dumps(dict(dict(reviewer='me', holes=False, seams=False,
                        images={x['id']: x['sheet_sha256'] for x in report['results']}), **extra)))
        return path

    def test_all_four_states_pass_only_after_review(self):
        reports = []
        for loader in run.LOADERS:
            for shader in run.SHADERS:
                paths = self.pair(loader=loader, shader=shader)
                first = run.compare(*paths)
                self.assertEqual('review-required', first['gate'])
                final = paths[:3] + [self.root / f'final-{loader}-{shader}']
                self.assertEqual('pass', run.compare(*final, review=self.review(first))['gate'])
                reports.append(final[3] / 'compare.json')
        self.assertEqual({'gate': 'pass'}, run.verdict(reports))
        with self.assertRaises(ValueError):
            run.verdict(reports[:3])

    def test_changed_pixels_fail(self):
        report = run.compare(*self.pair('changed'))
        self.assertEqual('fail', report['gate'])
        self.assertGreater(report['results'][0]['fraction'], 0.4)

    def test_review_with_holes_is_refused(self):
        paths = self.pair()
        first = run.compare(*paths)
        with self.assertRaises(ValueError):
            run.compare(*paths[:3], self.root / 'again', review=self.review(first, holes=True))

    def test_bad_runs_leave_no_receipt(self):
        for mode in ('silent', 'unsettled', 'terrain', 'edit'):
            self.assertEqual(2, self.capture(mode, mode), mode)
            self.assertFalse((self.root / mode / 'run.json').exists())

    def test_tampered_frame_or_mask_fails(self):
        paths = self.pair()
        mask = Image.open(self.root / 'masks/alps.png')
        ImageDraw.Draw(mask).rectangle((0, 0, 100, 100), fill=0)
        mask.save(self.root / 'masks/alps.png')
        with self.assertRaisesRegex(ValueError, 'mask changed'):
            run.compare(*paths)
        with (paths[1] / 'frames/alps.png').open('ab') as f:
            f.write(b'x')
        with self.assertRaisesRegex(ValueError, 'modified frame'):
            run.compare(*paths)

    def test_small_mask_and_user_profile_are_refused(self):
        Image.new('L', (1920, 1080), 0).save(self.root / 'empty.png')
        with self.assertRaises(ValueError):
            run.mask_coverage(self.root / 'empty.png')
        for path in ('/x/Library/Application Support/minecraft/a', '/x/ModrinthApp/profiles/a'):
            with self.assertRaises(ValueError):
                run.disposable(path)


if __name__ == '__main__':
    unittest.main()
