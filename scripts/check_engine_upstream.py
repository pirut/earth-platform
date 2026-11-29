#!/usr/bin/env python3
"""CI guard: cubic engine changes in Earth Platform must land in Chunks3 first.

Checks changed files against Earth Platform's cubic engine paths (excluding Earth-only
files). If any engine file changed, the PR body (from the PR_BODY environment variable)
must contain either a link matching github.com/pirut/mc-mods/pull/<n> or a line starting
with `Chunks3: n/a` followed by a real reason (at least 8 characters, not the placeholder).
Links and `Chunks3: n/a` lines inside fenced code blocks do not count.
"""
import argparse
import os
import re
import subprocess
import sys
import tempfile
from typing import Optional

# Must match the engine paths in PATHS of mods/chunks3/tools/port_from_earth.py (pirut/mc-mods).
# Its exact-file entries (the mixins json, the globe utils) and prefix entries (cubic, diagnostics
# incl. tests, platform, loader glue, water shader) are the engine files that port upstream.
ENGINE_EXACT_PATHS = (
    'minecraft/src/main/resources/earthplatform.cubic.mixins.json',
    'geography/src/main/java/io/earthplatform/geography/globe/NamedThreads.java',
    'geography/src/main/java/io/earthplatform/geography/globe/TickShare.java',
    'geography/src/main/java/io/earthplatform/geography/globe/DataWaits.java',
    'geography/src/main/java/io/earthplatform/geography/globe/MemoryPressure.java',
    'minecraft/src/test/java/io/earthplatform/geography/globe/MemoryPressureTest.java',
)

# Must match the engine path prefixes in PATHS of mods/chunks3/tools/port_from_earth.py (pirut/mc-mods).
ENGINE_PATH_PREFIXES = (
    'minecraft/src/main/java/io/earthplatform/minecraft/cubic/',
    'minecraft/src/test/java/io/earthplatform/minecraft/cubic/',
    'minecraft/src/main/java/io/earthplatform/minecraft/diagnostics/',
    'minecraft/src/test/java/io/earthplatform/minecraft/diagnostics/',
    'minecraft/src/main/java/io/earthplatform/minecraft/platform/',
    'minecraft/src/neoforge/java/io/earthplatform/minecraft/neoforge/',
    'fabric/src/main/java/io/earthplatform/minecraft/fabric/',
    'minecraft/src/main/resources/assets/earthplatform/shaders/core/earthplatform_water.',
)

# Copied from pirut/mc-mods: mods/chunks3/tools/port_from_earth.py (EARTH_ONLY).
# Earth's own parts of the engine package, and loader glue that only wires Earth's features.
EARTH_ONLY = re.compile(
    r'/cubic/(earth|play|jet)/|/mixin/(CubicJet\w*|Earth\w*|CubicBoat|CubicCurrentMove|GliderTurn|CubicWaterTint)Mixin\.java$'
    r'|/compat/(SableWind|CreateSkyCompat)\.java$|/mixin/compat/CreateSky\w*Mixin\.java$|/cubic/CubicSettings\.java$|EarthPlatform(NeoForge|Fabric|FabricClient)\.java$'
    r'|NeoForgeBuildCheck\.java$|/neoforge/mixin/(ElytraFlight|GliderChunkLoad)Mixin\.java$'
    r'|/fabric/mixin/(ElytraWear|PresetEditor)Mixin\.java$|(FirstVisit|Cubic)Bench\.java$'
)

CHUNKS3_PR_RE = re.compile(
    r'(?:^|[\s(<]|https?://(?:www\.)?)github\.com/pirut/mc-mods/pull/[1-9]\d*\b',
    re.IGNORECASE,
)

# Captures the reason after `Chunks3: n/a` (separator optional: `-`, `–`, `—`, `:` or spaces).
CHUNKS3_NA_RE = re.compile(
    r'^[ \t]*Chunks3:[ \t]*n/a(?:[ \t]*[-–—:][ \t]*|[ \t]+)(?P<reason>.*?)[ \t]*$',
    re.IGNORECASE | re.MULTILINE,
)

MIN_REASON_LENGTH = 8

FENCE_OPEN_RE = re.compile(r'^[ \t]*(`{3,}|~{3,})')

FAILURE_MESSAGE = (
    'Chunks3 is the home of the cubic engine: any change to the cubic engine that Earth Platform '
    'needs (cube storage, generation pipeline, far terrain/LOD renderer, lighting, networking, '
    'engine mixins, engine flags and settings) must be made in Chunks3 (pirut/mc-mods, '
    'mods/chunks3) first, in a Chunks3 PR, and Earth Platform then takes the same change with a '
    'link to that Chunks3 PR (https://github.com/pirut/mc-mods/pull/<n>) in this PR description. '
    'Earth Platform must never have an engine feature that Chunks3 lacks; if these changes are '
    'genuinely Earth-only, add a line starting with `Chunks3: n/a` followed by a real reason '
    '(at least 8 characters, not the placeholder) outside code blocks to the PR description and '
    'this check will re-run automatically.'
)


def is_engine_path(path: str) -> bool:
    norm = path.strip().replace('\\', '/')
    while norm.startswith('./'):
        norm = norm[2:]
    if not norm:
        return False
    in_engine = norm in ENGINE_EXACT_PATHS or any(
        norm.startswith(prefix) and len(norm) > len(prefix)
        for prefix in ENGINE_PATH_PREFIXES
    )
    if not in_engine:
        return False
    return EARTH_ONLY.search(norm) is None


def strip_fenced_code(text: str) -> str:
    """Blank out fenced code blocks (``` or ~~~), keeping line numbers. An unclosed fence runs to the end."""
    out = []
    fence = None
    for line in text.split('\n'):
        if fence is None:
            match = FENCE_OPEN_RE.match(line)
            if match:
                fence = match.group(1)
                out.append('')
            else:
                out.append(line)
            continue
        stripped = line.strip()
        if stripped and stripped == stripped[0] * len(stripped) and stripped[0] == fence[0] \
                and len(stripped) >= len(fence):
            fence = None
        out.append('')
    return '\n'.join(out)


def is_real_na_reason(reason: str) -> bool:
    text = reason.strip()
    if len(text) < MIN_REASON_LENGTH:
        return False
    if not re.search(r'[A-Za-z]', text):
        return False
    if '<reason>' in text.lower() or re.fullmatch(r'<[^<>]*>', text):
        return False
    return True


def has_upstream_reference(body: str) -> bool:
    normalized = (body or '').replace('\r\n', '\n').replace('\r', '\n')
    text = strip_fenced_code(normalized)
    if CHUNKS3_PR_RE.search(text):
        return True
    return any(is_real_na_reason(match.group('reason')) for match in CHUNKS3_NA_RE.finditer(text))


def check_changes(files: list[str], body: str) -> tuple[bool, list[str]]:
    engine_files = [f for f in files if is_engine_path(f)]
    if not engine_files:
        return True, []
    return has_upstream_reference(body), engine_files


def diff_command(base_ref: str) -> list[str]:
    # --no-renames: a move from an engine path to an excluded path must list both the deleted
    # engine path and the added one, so the deletion still trips the guard.
    return ['git', 'diff', '--no-renames', '--name-only', f'{base_ref}...HEAD']


def git_changed_files(base: str, cwd: Optional[str] = None) -> list[str]:
    base_ref = base if base.startswith('origin/') else f'origin/{base}'
    proc = subprocess.run(
        diff_command(base_ref),
        check=True,
        capture_output=True,
        text=True,
        cwd=cwd,
    )
    return [line for line in proc.stdout.splitlines() if line.strip()]


def _git_rename_repo_check() -> None:
    """Build a real repo with a move from an engine path into an Earth-only path and check the file list."""
    old = 'minecraft/src/main/java/io/earthplatform/minecraft/cubic/Engine.java'
    new = 'minecraft/src/main/java/io/earthplatform/minecraft/cubic/earth/Engine.java'
    with tempfile.TemporaryDirectory() as tmp:
        def git(*args: str) -> None:
            subprocess.run(
                ['git', '-c', 'user.name=ci', '-c', 'user.email=ci@example.invalid',
                 '-c', 'commit.gpgsign=false', *args],
                cwd=tmp, check=True, capture_output=True, text=True,
            )

        git('init', '-q')
        os.makedirs(os.path.join(tmp, os.path.dirname(old)))
        with open(os.path.join(tmp, old), 'w', encoding='utf-8') as fh:
            fh.write('class Engine {\n  int cubes = 0;\n}\n')
        git('add', '-A')
        git('commit', '-q', '-m', 'base')
        git('update-ref', 'refs/remotes/origin/main', 'HEAD')
        os.makedirs(os.path.join(tmp, os.path.dirname(new)))
        git('mv', old, new)
        git('commit', '-q', '-m', 'move engine into earth')
        files = git_changed_files('main', cwd=tmp)
        assert old in files and new in files, f'Rename hid the engine deletion: {files}'
        ok, engine = check_changes(files, '')
        assert not ok and old in engine, f'Expected the move to trip the guard, got {ok}, {engine}'


def run_self_test() -> int:
    path_cases = [
        # Engine files -> True
        ('minecraft/src/main/java/io/earthplatform/minecraft/cubic/CubeWorld.java', True),
        ('minecraft/src/main/java/io/earthplatform/minecraft/cubic/far/FarRenderer.java', True),
        ('minecraft/src/test/java/io/earthplatform/minecraft/cubic/CubeWorldTest.java', True),
        ('minecraft/src/main/java/io/earthplatform/minecraft/diagnostics/PerfTimer.java', True),
        ('minecraft/src/test/java/io/earthplatform/minecraft/diagnostics/PerfTimerTest.java', True),
        ('minecraft/src/main/java/io/earthplatform/minecraft/platform/LoaderHooks.java', True),
        ('minecraft/src/neoforge/java/io/earthplatform/minecraft/neoforge/CubicNeoForge.java', True),
        ('fabric/src/main/java/io/earthplatform/minecraft/fabric/CubicFabric.java', True),
        ('minecraft/src/main/resources/earthplatform.cubic.mixins.json', True),
        ('minecraft/src/main/resources/assets/earthplatform/shaders/core/earthplatform_water.fsh', True),
        ('minecraft/src/main/resources/assets/earthplatform/shaders/core/earthplatform_water.json', True),
        # Mapped globe utils and the memory-pressure test (exact files from PATHS)
        ('geography/src/main/java/io/earthplatform/geography/globe/NamedThreads.java', True),
        ('geography/src/main/java/io/earthplatform/geography/globe/TickShare.java', True),
        ('geography/src/main/java/io/earthplatform/geography/globe/DataWaits.java', True),
        ('geography/src/main/java/io/earthplatform/geography/globe/MemoryPressure.java', True),
        ('minecraft/src/test/java/io/earthplatform/geography/globe/MemoryPressureTest.java', True),
        ('./geography/src/main/java/io/earthplatform/geography/globe/TickShare.java', True),
        # Earth-only exclusions inside engine trees -> False
        ('minecraft/src/main/java/io/earthplatform/minecraft/cubic/earth/EarthGen.java', False),
        ('minecraft/src/main/java/io/earthplatform/minecraft/cubic/play/EarthConfig.java', False),
        ('minecraft/src/main/java/io/earthplatform/minecraft/cubic/jet/JetStream.java', False),
        ('minecraft/src/test/java/io/earthplatform/minecraft/cubic/earth/EarthGenTest.java', False),
        ('minecraft/src/test/java/io/earthplatform/minecraft/cubic/play/EarthPlayTest.java', False),
        ('minecraft/src/test/java/io/earthplatform/minecraft/cubic/jet/JetStreamTest.java', False),
        ('minecraft/src/main/java/io/earthplatform/minecraft/cubic/mixin/EarthSkyMixin.java', False),
        ('minecraft/src/main/java/io/earthplatform/minecraft/cubic/mixin/CubicJetBoostMixin.java', False),
        ('minecraft/src/main/java/io/earthplatform/minecraft/cubic/compat/SableWind.java', False),
        ('minecraft/src/main/java/io/earthplatform/minecraft/cubic/CubicSettings.java', False),
        ('minecraft/src/main/java/io/earthplatform/minecraft/cubic/FirstVisitBench.java', False),
        ('minecraft/src/test/java/io/earthplatform/minecraft/diagnostics/CubicBench.java', False),
        ('minecraft/src/neoforge/java/io/earthplatform/minecraft/neoforge/EarthPlatformNeoForge.java', False),
        ('minecraft/src/neoforge/java/io/earthplatform/minecraft/neoforge/mixin/ElytraFlightMixin.java', False),
        ('fabric/src/main/java/io/earthplatform/minecraft/fabric/EarthPlatformFabricClient.java', False),
        ('fabric/src/main/java/io/earthplatform/minecraft/fabric/mixin/PresetEditorMixin.java', False),
        # Non-mapped siblings of the globe utils -> False
        ('geography/src/main/java/io/earthplatform/geography/globe/Globe.java', False),
        ('geography/src/main/java/io/earthplatform/geography/globe/NamedThreadsHelper.java', False),
        ('minecraft/src/test/java/io/earthplatform/geography/globe/OtherTest.java', False),
        # Non-engine files -> False
        ('geography/src/main/java/io/earthplatform/geography/Climate.java', False),
        ('CONTRIBUTING.md', False),
        ('AGENTS.md', False),
        ('scripts/check_engine_upstream.py', False),
    ]
    for path, expected in path_cases:
        actual = is_engine_path(path)
        assert actual is expected, f'is_engine_path({path!r}) = {actual}, expected {expected}'

    body_cases = [
        # Real links and reasons -> True
        ('Upstream: https://github.com/pirut/mc-mods/pull/48', True),
        ('See [Chunks3 PR](https://github.com/pirut/mc-mods/pull/102).', True),
        ('github.com/pirut/mc-mods/pull/7', True),
        ('Summary\r\nChunks3: n/a — Earth-only wiring change\r\n', True),
        ('Chunks3: n/a: test fixture for Earth coordinates', True),
        ('  chunks3: N/A Earth-only log tweak', True),
        ('Chunks3: n/a - Earth-only mixin registration', True),
        # No reference -> False
        ('', False),
        ('Just a regular PR description with no link.', False),
        ('https://not-github.com/pirut/mc-mods/pull/48', False),
        ('https://github.com/pirut/mc-mods/pull/0', False),
        ('https://github.com/pirut/earth-platform/pull/335', False),
        ('Chunks3: n/a', False),
        ('Chunks3: n/a   ', False),
        ('Chunks3: n/a - ', False),
        ('Not at line start: Chunks3: n/a reason', False),
        # Placeholder and too-short or punctuation-only reasons -> False
        ('Chunks3: n/a <reason>', False),
        ('Chunks3: n/a: <reason>', False),
        ('Chunks3: n/a — <reason here>', False),
        ('Chunks3: n/a — short', False),
        ('Chunks3: n/a — ----------', False),
        ('Chunks3: n/a — 12345678', False),
        ('Chunks3: n/a — .........', False),
        # Links and n/a lines inside fenced code blocks -> False
        ('```\nhttps://github.com/pirut/mc-mods/pull/48\n```', False),
        ('~~~text\nUpstream: https://github.com/pirut/mc-mods/pull/48\n~~~', False),
        ('```\nChunks3: n/a — Earth-only wiring change\n```', False),
        ('````\n```\nhttps://github.com/pirut/mc-mods/pull/48\n```\n````', False),
        ('```\nunclosed fence\nhttps://github.com/pirut/mc-mods/pull/48', False),
        # Same content outside a fence still counts -> True
        ('```\nexample only\n```\nhttps://github.com/pirut/mc-mods/pull/48', True),
        ('```\nexample only\n```\nChunks3: n/a — Earth-only wiring change', True),
        ('~~~\ncode\n~~~\n\nChunks3: n/a — Earth-only wiring change', True),
    ]
    for body, expected in body_cases:
        actual = has_upstream_reference(body)
        assert actual is expected, f'has_upstream_reference({body!r}) = {actual}, expected {expected}'

    # Diff command must ask git for no renames
    assert '--no-renames' in diff_command('origin/main'), f'diff command lacks --no-renames: {diff_command("origin/main")}'

    # End-to-end check_changes cases
    ok, eng = check_changes(['CONTRIBUTING.md', 'minecraft/src/main/java/io/earthplatform/minecraft/cubic/earth/Foo.java'], '')
    assert ok and eng == [], f'Expected pass with no engine files, got {ok}, {eng}'

    ok, eng = check_changes(['minecraft/src/main/java/io/earthplatform/minecraft/cubic/CubeWorld.java'], '')
    assert not ok and len(eng) == 1, f'Expected fail on engine file without link, got {ok}, {eng}'

    ok, eng = check_changes(
        ['minecraft/src/main/java/io/earthplatform/minecraft/cubic/CubeWorld.java'],
        'Ports https://github.com/pirut/mc-mods/pull/48',
    )
    assert ok and len(eng) == 1, f'Expected pass with Chunks3 PR link, got {ok}, {eng}'

    ok, eng = check_changes(
        ['minecraft/src/main/resources/earthplatform.cubic.mixins.json'],
        'Chunks3: n/a — registers Earth-only mixin',
    )
    assert ok and len(eng) == 1, f'Expected pass with Chunks3: n/a reason, got {ok}, {eng}'

    # A list holding both sides of a move out of the engine tree must still trip the guard
    moved = [
        'minecraft/src/main/java/io/earthplatform/minecraft/cubic/Engine.java',
        'minecraft/src/main/java/io/earthplatform/minecraft/cubic/earth/Engine.java',
    ]
    ok, eng = check_changes(moved, '')
    assert not ok and eng == [moved[0]], f'Expected the deleted engine path to trip the guard, got {ok}, {eng}'

    # Real repo: a rename must report both paths
    _git_rename_repo_check()

    total = len(path_cases) + len(body_cases) + 7
    print(f'Self-test passed ({total} checks).')
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base', default='main', help='Base branch name (compared via origin/<base>...HEAD).')
    parser.add_argument('--files-file', help='Read newline-separated changed files from a file ("-" for stdin) instead of git diff.')
    parser.add_argument('--self-test', action='store_true', help='Run built-in unit tests and exit.')
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()

    if args.files_file:
        if args.files_file == '-':
            files = [line.strip() for line in sys.stdin if line.strip()]
        else:
            with open(args.files_file, encoding='utf-8') as fh:
                files = [line.strip() for line in fh if line.strip()]
    else:
        files = git_changed_files(args.base)

    body = os.environ.get('PR_BODY', '')
    ok, engine_files = check_changes(files, body)
    if not engine_files:
        print('No cubic engine files changed; Chunks3 upstream check passed.')
        return 0
    if ok:
        print(f'Cubic engine files changed ({len(engine_files)}); Chunks3 reference found.')
        return 0

    print('Cubic engine files changed in this PR:', file=sys.stderr)
    for path in engine_files:
        print(f'  - {path}', file=sys.stderr)
    print('', file=sys.stderr)
    print(FAILURE_MESSAGE, file=sys.stderr)
    return 1


if __name__ == '__main__':
    sys.exit(main())
