"""Run back-to-back CubicBench or FirstVisitBench methods on one actual server loader (macOS)."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import time

HERE = Path(__file__).resolve().parent
PROBE = HERE.parent / "worldgate/probe/run.py"
sys.path.insert(0, str(PROBE.parents[1]))
from inventory import hashes


def write(path, data):
    path.write_text(json.dumps(data, indent=2) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("loader", choices=("fabric", "neoforge"))
    parser.add_argument("checkout", type=Path)
    parser.add_argument("gradle", type=Path)
    parser.add_argument("cache", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("benchmark", choices=("CubicBench", "FirstVisitBench"))
    parser.add_argument("--warm", action="store_true")
    parser.add_argument("--pairs", type=int, default=5)
    parser.add_argument("--seconds", type=int, default=600)
    parser.add_argument("--max-load", type=float, default=30)
    args = parser.parse_args()
    if sys.platform != "darwin" or args.pairs < 1 or args.seconds <= 0:
        parser.error("expected macOS, positive pair count and time cap")
    cache, out = args.cache.resolve(), args.out.resolve()
    if not cache.is_dir():
        parser.error("provide a separate agent-owned tile cache directory")
    out.mkdir(mode=0o700, parents=True, exist_ok=False)
    settings = dict(EARTH_SERVER_BENCH=args.benchmark, EARTH_BENCH=str(cache), EARTH_VISIT=str(cache),
                    EARTH_BENCH_AT="Greenwich,45.0,0.0", EARTH_VISIT_AT="Greenwich,45.0,0.0",
                    EARTH_BENCH_THREADS="2", EARTH_BENCH_FAR="8", EARTH_BENCH_LEVEL="1",
                    EARTH_BENCH_LEVEL_MAX="8", EARTH_BENCH_STREAMS="0", EARTH_VISIT_CORES="4",
                    EARTH_VISIT_FAR_MOST="2", EARTH_VISIT_SEARCH="256", EARTH_VISIT_SECONDS=str(args.seconds))
    env = {k: v for k, v in os.environ.items() if not k.startswith(("EARTH_BENCH", "EARTH_VISIT"))}
    env.update(settings)
    env["JAVA_TOOL_OPTIONS"] = "-XX:ActiveProcessorCount=4 -Xms512m -Xmx4g"
    write(out / "invocation.json", dict(loader=args.loader, mode="warm" if args.warm else "old-vs-old",
         machine=subprocess.check_output(["sysctl", "hw.model", "hw.memsize", "hw.ncpu"], text=True),
         java=subprocess.check_output([Path(env["JAVA_HOME"]) / "bin/java", "-version"], stderr=subprocess.STDOUT, text=True),
         settings=settings, jvm=env["JAVA_TOOL_OPTIONS"], maxLoad=args.max_load))
    before = hashes(cache)
    if not args.warm and not before:
        parser.error("measured pairs require a populated cache")
    write(out / "cache-before.json", before)
    for pair in range(1 if args.warm else args.pairs):
        for member in (["warm"] if args.warm else ["a", "b"]):
            start_load = os.getloadavg()
            if not args.warm and start_load[0] > args.max_load:
                write(out / "HOLD.json", dict(load=start_load, pair=pair + 1, member=member))
                return 2
            run = out / f"{pair + 1:02d}-{member}"
            cmd = [sys.executable, str(PROBE), str(args.checkout.resolve()), args.loader,
                   str(args.gradle.resolve()), str(cache), str(run)]
            if args.warm:
                cmd.append("--warm")
            else:
                cmd.extend(["--cache-manifest", str(out / "cache-before.json")])
                # Gradle client/daemon and the test server use local sockets.
                cmd[:0] = ["/usr/bin/sandbox-exec", "-p",
                           '(version 1)(allow default)(deny network-outbound (remote ip))'
                           '(allow network-outbound (remote ip "localhost:*"))']
            process = subprocess.Popen(cmd, env=env)
            pidfile = run / "capture/bench.pid"
            samples = []
            pid = None
            while process.poll() is None:
                if pid is None and pidfile.exists():
                    raw = pidfile.read_text().strip()
                    if raw.isdigit():
                        pid = int(raw)
                if pid is not None:
                    rss = subprocess.run(["ps", "-o", "rss=", "-p", str(pid)], capture_output=True, text=True)
                    if rss.stdout.strip().isdigit():
                        samples.append(int(rss.stdout.strip()) * 1024)
                time.sleep(1)
            after = hashes(cache)
            receipt = run / "capture/benchmark.json"
            # A run can fail before the probe creates its run directory.
            write(out / f"{run.name}-result.json", dict(exit=process.returncode, before=start_load,
                  after=os.getloadavg(), cacheUnchanged=before == after, sampleCount=len(samples),
                  maxSampledRssBytes=max(samples, default=None),
                  benchmark=json.loads(receipt.read_text()) if receipt.exists() else None))
            if process.returncode or not receipt.is_file() or not samples or (not args.warm and before != after):
                return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
