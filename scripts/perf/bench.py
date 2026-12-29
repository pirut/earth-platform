#!/usr/bin/env python3
"""Run one benchmark case, check that it completed, and compare its fingerprints.

One command a case (see README.md, "Comparable cases"):

    python3 scripts/perf/bench.py CASE --cache DIR --warm      # once, online: fills DIR
    python3 scripts/perf/bench.py CASE --cache DIR --repeat 2  # measured, offline

Needs JAVA_HOME and the build inputs of docs/BUILDING.md.
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
CASES = ("visit", "wilderness", "city-v1", "city-waterfront-v2", "city-horizon-v3")
# Caches the mod works out from downloads. They go before every run, so each run does the same work.
DERIVED = ("processed", "bare-earth-v1")
MARKER = ".earth-bench-cache"
REPORT = ("simulated arrival", "-- ", "arrived ", "far drawn", "in view with", "prepare (data fetch)",
          "landing spot", "city plan", "cubes:", "near individual", "city save", "codec per cube", "far level",
          "far:", "stand-ins:", "tick stand-in")


def fingerprints(log):
    """The fingerprint lines of a log, without the timings that share them."""
    found = []
    for line in log.splitlines():
        line = line.strip()
        for pattern in (r"^(far level \d+):.*fingerprint (\w+)$", r"^(cube network bytes).*fingerprint (\w+)$",
                        r"^(far):.*fingerprint (\w+)$", r"^(cubes): (\d+, fingerprint \w+)$",
                        r"^(far fingerprints):(.+)$", r"^(stand-in fingerprints):(.+)$",
                        r"^(fingerprint of everything): (\w+)$",
                        r"^(city save): .*(block entities \d+, entities \d+)$"):
            match = re.match(pattern, line)
            if match:
                found.append(f"{match[1]}: {match[2].strip()}")
    return found


def other_java():
    """How many other Java processes run, or None where there is no way to tell."""
    command = ["tasklist", "/NH"] if os.name == "nt" else ["pgrep", "-x", "java"]
    try:
        out = subprocess.run(command, capture_output=True, text=True).stdout
    except OSError:
        return None
    return sum(1 for line in out.splitlines()
               if (line.lower().startswith(("java.exe", "javaw.exe")) if os.name == "nt" else line.strip()))


def prepare_cache(cache):
    if cache.exists() and any(cache.iterdir()) and not (cache / MARKER).is_file():
        sys.exit(f"{cache} is not empty and has no {MARKER}: give the benchmarks a folder of their own, never a game's cache")
    cache.mkdir(parents=True, exist_ok=True)
    (cache / MARKER).touch()


def pinned_world(out, case):
    source = HERE / "pins" / f"{case}.properties"
    folder = out / "worlds" / case
    folder.mkdir(parents=True, exist_ok=True)
    pin = folder / "generator.properties"
    if pin.exists() and pin.read_bytes() != source.read_bytes():
        sys.exit(f"{pin} differs from {source}: use another --out")
    shutil.copyfile(source, pin)
    return pin


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("case", choices=CASES)
    parser.add_argument("--cache", type=Path, required=True, help="download cache used by the benchmarks only")
    parser.add_argument("--out", type=Path, help="logs and world folders (default: <cache>-runs)")
    parser.add_argument("--warm", action="store_true", help="run online to fill the cache")
    parser.add_argument("--repeat", type=int, default=1, help="runs that must agree on every fingerprint")
    parser.add_argument("--baseline", type=Path, default=ROOT / "docs/perf/benchmarks-9b3dc591.json")
    parser.add_argument("--gradle", default=os.environ.get("GRADLE_921")
                        or str(ROOT / "minecraft" / ("gradlew.bat" if os.name == "nt" else "gradlew")))
    parser.add_argument("--heap", default="4g")
    parser.add_argument("--no-baseline", action="store_true", help="compare with nothing, to record a new baseline")
    args = parser.parse_args()
    if args.repeat < 1:
        parser.error("--repeat must be at least 1")
    # Windows runs gradle.bat only when it is named or looked up.
    args.gradle = shutil.which(args.gradle) or args.gradle
    expected = None
    if not args.warm and not args.no_baseline:
        if not args.baseline.is_file():
            sys.exit(f"FAILED: no baseline file {args.baseline} (--no-baseline to record one)")
        expected = json.loads(args.baseline.read_text(encoding="utf-8")).get(args.case)
        if not expected:
            sys.exit(f"FAILED: {args.baseline.name} has no {args.case} (--no-baseline to record one)")
    cache = args.cache.resolve()
    out = (args.out or cache.with_name(cache.name + "-runs")).resolve()
    prepare_cache(cache)
    (out / "logs").mkdir(parents=True, exist_ok=True)

    env = {k: v for k, v in os.environ.items() if not k.startswith(("EARTH_BENCH", "EARTH_VISIT"))}
    env["EARTH_BENCH_HEAP"] = args.heap
    if args.case == "visit":
        # A new world pinned by CubicSettings as the game does today, not the frozen wilderness pin.
        test = "FirstVisitBench"
        env.update(EARTH_VISIT=str(cache), EARTH_VISIT_SECONDS="1200", EARTH_VISIT_OFFLINE="0" if args.warm else "1")
    else:
        test = "CubicBench"
        pin = pinned_world(out, args.case)
        env.update(EARTH_BENCH=str(cache), EARTH_BENCH_WORLD=str(pin), EARTH_BENCH_FAR="64",
                   EARTH_BENCH_WARM="1" if args.warm else "0")

    runs = []
    for number in range(1, args.repeat + 1):
        for derived in DERIVED:
            if (cache / derived).exists():
                shutil.rmtree(cache / derived)
        busy = other_java()
        log = out / "logs" / f"{args.case}-{'warm' if args.warm else 'run'}-{time.strftime('%Y%m%d-%H%M%S')}-{number}.log"
        command = [args.gradle, "--no-daemon", "-I", str(HERE / "bench-heap.gradle"), "test",
                   "--tests", f"*{test}", "--rerun"]
        start = time.monotonic()
        with log.open("w", encoding="utf-8") as stream:
            code = subprocess.run(command, cwd=ROOT / "minecraft", env=env, stdout=stream,
                                  stderr=subprocess.STDOUT).returncode
        text = log.read_text(encoding="utf-8", errors="replace")
        for line in text.splitlines():
            if line.strip().startswith(REPORT) or " processors, " in line:
                print(line.strip())
        prints = fingerprints(text)
        print(f"run {number}: exit {code}, {time.monotonic() - start:.0f} s with Gradle, {log}")
        print("timings: " + ("idleness unknown (no way to list processes)" if busy is None else
                             f"NOT IDLE ({busy} other Java processes at the start)" if busy else
                             "no other Java process at the start"))
        if code or not any(line.startswith(("fingerprint of everything", "far fingerprints")) for line in prints):
            print("\n".join(text.splitlines()[-60:]))
            sys.exit(f"FAILED: {args.case} did not complete")
        for line in prints:
            print("  " + line)
        runs.append(prints)

    if any(run != runs[0] for run in runs):
        sys.exit("FAILED: the runs do not agree on their fingerprints")
    if len(runs) > 1:
        print(f"all {len(runs)} runs agree on {len(runs[0])} fingerprint lines")
    if expected is not None:
        if expected != runs[0]:
            changed = [f"  baseline {line}" for line in expected if line not in runs[0]]
            changed += [f"  now      {line}" for line in runs[0] if line not in expected]
            sys.exit(f"DIFFERENT from {args.baseline.name}:\n" + "\n".join(changed))
        else:
            print(f"same as {args.baseline.name}")


if __name__ == "__main__":
    main()
