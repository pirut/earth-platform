#!/usr/bin/env python3
"""Old-engine fault traces on a real dedicated server (agent-made worlds only).

One invocation boots one server on a run directory under
``~/.t3/status-reports/earth-on-chunks3/baseline/runs/fault-NAME`` and drives
``FaultCorpus`` through ``EARTH_FAULT_*`` environment variables. With ``--kill LABEL`` the server
parks at that boundary and this script SIGKILLs *only that server JVM* (its pid is read from the
marker the server wrote, and checked to belong to this run directory). ``--reuse NAME`` boots again
on a previous run's directory, which is how a restart is measured:

    run.py --checkout CHECKOUT --gradle GRADLE --loader neoforge --name nf-control --mode script
    run.py --checkout CHECKOUT --gradle GRADLE --loader neoforge --name nf-k1 --mode script --kill r2.after-carrier
    run.py --checkout CHECKOUT --gradle GRADLE --loader neoforge --name nf-k1-restart --mode verify --reuse nf-k1

It never touches a launcher, an account or an existing game world, and kills nothing else.
"""
import argparse, hashlib, json, os, pathlib, shutil, signal, subprocess, sys, time

P = pathlib.Path

EVIDENCE = P.home() / '.t3/status-reports/earth-on-chunks3/baseline'

a = argparse.ArgumentParser()
a.add_argument('--loader', choices=['neoforge', 'fabric'], required=True)
a.add_argument('--name', required=True)
a.add_argument('--mode', choices=['script', 'verify', 'io', 'damaged'], default='script')
a.add_argument('--kill', default='')
a.add_argument('--reuse', help='boot again on the run directory of this earlier fault run')
a.add_argument('--timeout', type=int, default=2400)
a.add_argument("--checkout", type=P, required=True, help="disposable pinned worktree with the probe installed")
a.add_argument("--gradle", required=True)
args = a.parse_args()
ROOT = args.checkout.resolve()
for label in (args.name, args.reuse):
    if label is not None and (not label or P(label).name != label or label in (".", "..")):
        a.error("use a simple run name")
if args.reuse and not (EVIDENCE / "faults" / args.reuse / "status.json").is_file():
    a.error("reuse requires a completed earlier fault trace")

run = EVIDENCE / 'runs' / ('fault-' + (args.reuse or args.name))
out = EVIDENCE / 'faults' / args.name
if out.exists():
    raise SystemExit('Refusing to reuse output path ' + str(out))
if args.reuse:
    if not run.is_dir():
        raise SystemExit('No run directory to reuse: ' + str(run))
elif run.exists():
    raise SystemExit('Refusing to reuse run path ' + str(run))
out.mkdir(parents=True)

if not args.reuse:
    run.mkdir(parents=True)
    (run / 'eula.txt').write_text('eula=true\n')
    (run / 'server.properties').write_text(
        'server-ip=127.0.0.1\nlevel-name=world\nlevel-seed=339088\nonline-mode=false\nserver-port=0\nspawn-protection=0\nview-distance=2\n'
        'simulation-distance=2\ngenerate-structures=false\nmax-tick-time=-1\nlevel-type=minecraft:flat\n'
        'generator-settings={"layers":[{"block":"minecraft:bedrock","height":1}],"biome":"minecraft:plains","features":false,"lakes":false,"structure_overrides":[]}\n')
    pin = run / 'world/dimensions/earthplatform/cubic/generator.properties'
    pin.parent.mkdir(parents=True)
    pin.write_text('generator=highlands-v1\n')

# The disk a restart will find, copied before anything boots on it.
dimension = run / 'world/dimensions/earthplatform/cubic'
if args.reuse and dimension.exists():
    shutil.copytree(dimension, out / 'disk-on-arrival', dirs_exist_ok=False)

env = os.environ.copy()
env['EARTH_FAULT_OUTPUT'] = str(out)
env['EARTH_FAULT_MODE'] = args.mode
env['EARTH_FAULT_KILL'] = args.kill
cmd = [args.gradle, '--no-daemon', '--max-workers=3', '--console=plain', 'runServer',
       '-PbaselineRun=' + str(run), '-PbaselineOutput=' + str(out / 'unused-baseline-output'),
       '-PbaselineCache=' + str(EVIDENCE / 'frozen-cache'), '-PbaselineWarm=false']
head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
(out / 'invocation.json').write_text(json.dumps({
    'command': cmd, 'source': head, 'loader': args.loader, 'mode': args.mode, 'kill': args.kill, 'reuse': args.reuse,
    'harnessHashes': {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in [
        ROOT / 'minecraft/src/main/java/io/earthplatform/minecraft/diagnostics/FaultCorpus.java', P(__file__).resolve()]},
    'startedAt': time.strftime('%Y-%m-%dT%H:%M:%S%z')}, indent=2))

log = (out / 'runtime.log').open('w')
proc = subprocess.Popen(cmd, cwd=ROOT / ('fabric' if args.loader == 'fabric' else 'minecraft'), env=env, stdout=log,
                        stderr=subprocess.STDOUT, start_new_session=True)
deadline = time.time() + args.timeout
killed = None
while time.time() < deadline:
    if proc.poll() is not None:
        break
    marker = out / 'kill-marker'
    if args.kill and marker.exists():
        lines = marker.read_text().split()
        if len(lines) == 2 and lines[1] == args.kill:
            pid = int(lines[0])
            cwd = subprocess.run(['lsof', '-a', '-p', str(pid), '-d', 'cwd', '-Fn'], capture_output=True, text=True).stdout
            if ('n' + str(run.resolve())) not in cwd.split('\n') and ('n' + str(run)) not in cwd.split('\n'):
                # The server JVM runs with the run directory as its working directory; refuse any other process.
                print('Marker pid does not belong to this run; not killing', pid, cwd[:200], file=sys.stderr)
            else:
                os.kill(pid, signal.SIGKILL)
                killed = {'pid': pid, 'label': lines[1], 'at': time.strftime('%H:%M:%S')}
                (out / 'killed.json').write_text(json.dumps(killed))
                try:
                    proc.wait(timeout=120)
                except subprocess.TimeoutExpired:
                    os.killpg(proc.pid, signal.SIGTERM)  # the gradle process group this script started
                break
    time.sleep(0.2)
else:
    os.killpg(proc.pid, signal.SIGTERM)
    raise SystemExit('Timed out')
log.close()

# Snapshot what the death (or the clean stop) left, before any restart touches it.
if dimension.exists():
    shutil.copytree(dimension, out / 'disk-after', dirs_exist_ok=False)
status = 'killed' if killed else ('COMPLETE' if (out / 'COMPLETE').exists() else ('FAILED' if (out / 'FAILED').exists() else 'ended-without-marker'))
(out / 'status.json').write_text(json.dumps({'status': status, 'killed': killed, 'gradleExit': proc.returncode}))
print(status)
raise SystemExit(0 if status == ('killed' if args.kill else 'COMPLETE') else 1)
