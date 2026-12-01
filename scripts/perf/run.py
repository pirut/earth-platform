#!/usr/bin/env python3
"""Fresh-JVM old/old paired benchmark evidence, serial loads, agent-owned cache only."""
import argparse, hashlib, json, os, pathlib, platform, re, subprocess, time
P = pathlib.Path
ROOT = P(__file__).resolve().parents[2]
BASE = P.home()/'.t3/status-reports/earth-on-chunks3/baseline/perf'
JAVA = '/opt/homebrew/opt/openjdk@21/bin/'

def call(*args):
    return subprocess.check_output(args, text=True, stderr=subprocess.STDOUT).strip()

def hashes(root):
    return {str(p.relative_to(root)): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(root.rglob('*')) if p.is_file()}

def machine():
    return {'utc': call('date', '-u'), 'platform': platform.platform(), 'load': os.getloadavg(),
            'uptime': call('uptime'), 'memory': call('vm_stat'),
            'hardware': call('sysctl', 'hw.model', 'hw.memsize', 'hw.ncpu', 'machdep.cpu.brand_string'),
            'cpuProcesses': call('ps', '-A', '-o', 'pid,pcpu,rss,comm', '-r')[:12000]}

parser = argparse.ArgumentParser()
parser.add_argument('--name', required=True)
parser.add_argument('--cache-name', default='tile-cache', help='Agent-owned cache directory under the performance evidence root')
parser.add_argument('--pairs', type=int, default=5)
parser.add_argument('--max-load', type=float, default=30, help='Hold measured members above this one-minute load')
parser.add_argument('--warm', action='store_true')
parser.add_argument('--place', default='Greenwich,45.0,0.0')
parser.add_argument('--seconds', type=int, default=600)
parser.add_argument('--bench', choices=['both','CubicBench','FirstVisitBench'], default='both')
a = parser.parse_args()
if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]*', a.name) or not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]*', a.cache_name) or a.cache_name == a.name or a.pairs < 1 or a.seconds < 1:
    parser.error('Use a simple unique name, positive pairs and seconds')
out = BASE/a.name
out.mkdir(parents=True, exist_ok=False)
cache = BASE/a.cache_name
if cache.is_symlink(): raise ValueError('expected an agent-owned cache directory')
cache.mkdir(exist_ok=True)
cp = (BASE/'classpath.txt').read_text().strip()
# Preserve loader/module properties; the perf heap is explicitly fixed below.
loader_args = [s for s in json.loads((BASE/'jvm-args.json').read_text()) if not s.startswith(('-Xmx','-Xms'))]
subprocess.run([JAVA+'javac', '-d', str(out), str(ROOT/'scripts/perf/BenchProcess.java')], check=True)
env = os.environ.copy()
env.update(EARTH_BENCH=str(cache), EARTH_VISIT=str(cache), EARTH_BENCH_AT=a.place,
           EARTH_VISIT_AT=a.place, EARTH_BENCH_THREADS='2', EARTH_BENCH_FAR='8',
           EARTH_BENCH_LEVEL='1', EARTH_BENCH_LEVEL_MAX='8', EARTH_BENCH_STREAMS='0',
           EARTH_VISIT_CORES='4', EARTH_VISIT_FAR_MOST='2', EARTH_VISIT_SEARCH='256',
           EARTH_VISIT_SECONDS=str(a.seconds))
settings = {k:v for k,v in env.items() if k.startswith(('EARTH_BENCH','EARTH_VISIT'))}
meta = {'source':call('git','-C',str(ROOT),'rev-parse','HEAD'), 'java':call(JAVA+'java','-version'),
        'settings':settings, 'loadCeiling':a.max_load, 'loaderJvmArgs':loader_args,
        'loaderLaunchFiles':{p.name:p.read_text() for p in (ROOT/'minecraft/build/moddev/junit').glob('*.txt')},
        'classPathSha256':hashlib.sha256(cp.encode()).hexdigest(),
        'harness':hashes(ROOT/'scripts/perf'),
        'benchmarkSources':{name:hashlib.sha256((ROOT/'minecraft/src/test/java/io/earthplatform/minecraft/cubic'/name).read_bytes()).hexdigest() for name in ['CubicBench.java','FirstVisitBench.java']}, 'mode':'network-warmup' if a.warm else 'old-vs-old',
        'loader':'NeoForge test classpath; no retail loader startup', 'initialMachine':machine()}
(out/'invocation.json').write_text(json.dumps(meta,indent=2))
(cache_manifest := out/'cache-before.json').write_text(json.dumps(hashes(cache), indent=2))
benches = ['CubicBench','FirstVisitBench'] if a.bench == 'both' else [a.bench]
receipts = []
for pair in range(1 if a.warm else a.pairs):
    for bench in benches:
        for member in (['warm'] if a.warm else ['a','b']):
            if not a.warm and os.getloadavg()[0] > a.max_load:
                (out/'HOLD.json').write_text(json.dumps({'reason':'Host load exceeds measurement ceiling', 'ceiling':a.max_load, 'machine':machine()},indent=2))
                raise SystemExit('HOLD: host load above ceiling; no measured member started')
            run = out/f'{pair+1:02}-{bench}-{member}'; run.mkdir()
            before = hashes(cache)
            (run/'machine-before.json').write_text(json.dumps(machine(),indent=2))
            cmd = ['/usr/bin/time','-l'] + ([] if a.warm else ['/usr/bin/sandbox-exec','-p','(version 1)(allow default)(deny network*)']) + [JAVA+'java'] + loader_args + ['-Xms512m','-Xmx4g','-XX:ActiveProcessorCount=4',
                   '-cp',str(out)+os.pathsep+cp,'BenchProcess',bench,str(run/'metrics.json')]
            (run/'command.json').write_text(json.dumps(cmd,indent=2))
            start = time.monotonic()
            with (run/'stdout.log').open('w') as stdout, (run/'time-stderr.log').open('w') as stderr:
                process = subprocess.Popen(cmd,cwd=run,env=env,stdout=stdout,stderr=stderr)
                # A subprocess timeout is intentionally omitted: never kill a worker with unfinished writes.
                code = process.wait()
            process_seconds = time.monotonic()-start
            after = hashes(cache)
            receipt = {'pair':pair+1,'benchmark':bench,'member':member,'exit':code,
                       'wallSeconds':process_seconds,'cacheUnchanged':before==after,
                       'loadAfter':os.getloadavg()}
            if (run/'metrics.json').exists(): receipt.update(json.loads((run/'metrics.json').read_text()))
            (run/'machine-after.json').write_text(json.dumps(machine(),indent=2))
            receipts.append(receipt)
            (out/'results.json').write_text(json.dumps(receipts,indent=2))
            print(json.dumps(receipt),flush=True)
            if code and not a.warm: raise SystemExit(code)
            if not a.warm and before != after:
                raise SystemExit('Cache changed: warm it completely before treating this as offline evidence')
(out/'cache-after.json').write_text(json.dumps(hashes(cache),indent=2))

raise SystemExit(1 if any(r['exit'] for r in receipts) else 0)
