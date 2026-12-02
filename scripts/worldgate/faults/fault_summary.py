#!/usr/bin/env python3
"""Turn the old-engine fault evidence (JSON from OldEngineFaultTraceTest, trace.jsonl from FaultCorpus runs) into tables.

    fault_summary.py [EVIDENCE_DIR]   # default ~/.t3/status-reports/earth-on-chunks3/baseline/faults

Writes FAULT-TABLES.md next to the evidence. Nothing here interprets the results; it only lays them out.
"""
import json, pathlib, sys

BASE = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else pathlib.Path.home() / '.t3/status-reports/earth-on-chunks3/baseline/faults'
out = []

def short(cubes):
    return ' / '.join('%s:%s' % (c.split(',')[0].strip('['), v if isinstance(v, str) else ('r' + ','.join(map(str, v)))) for c, v in cubes.items())

java = BASE / 'java'
if (java / 'process-kills.json').exists():
    kills = json.load(open(java / 'process-kills.json'))
    out.append('## Process death (SIGKILL of a child JVM running the production CubeStorage)\n')
    out.append('Cubes are C=[2,3,-1] and N=[3,3,-1] (region A) and R=[10,3,-1] (region B); `rN` is the control run\'s state after round N (r0 = seeded disk). Several rounds listed means the cube did not change between them.\n')
    out.append('| boundary | last acked flush | disk after death (C / N / R) | temp files left | replayed after restart | vanished |')
    out.append('|---|---:|---|---|---|---|')
    for r in kills:
        out.append('| %s | %s | %s | %s | %s | %s |' % (r['scenario'], r['lastAcknowledgedFlush'], short(r['diskMatchesRoundPerCube']),
                   len(r['leftoverFiles']), len(r['replayedExecutionsAfterRestart']), len(r['idsVanishedFromDisk'])))
    out.append('')
if (java / 'io-faults.json').exists():
    faults = json.load(open(java / 'io-faults.json'))
    out.append('## Injected I/O failures (production CubeStorage over a pass-through file system)\n')
    out.append('| scenario | flush outcomes | disk after flush 1 / 2 / 3 (C / N / R) | final disk equals memory | signals | temp files |')
    out.append('|---|---|---|---|---|---|')
    for r in faults:
        after = r['diskRoundsAfterEachFlush']
        cols = ' ; '.join(short(after[k]) for k in sorted(after))
        sig = '; '.join(s[:60] for s in r['errorSignals'] if not s.startswith('flush.fail'))
        out.append('| %s | %s | %s | %s | %s | %s |' % (r['scenario'], ', '.join(r['flushOutcomes']), cols, r['diskEqualsInMemoryFinalState'], sig, len(r['leftoverFiles'])))
    out.append('')

for run in sorted(p for p in BASE.iterdir() if p.is_dir() and p.name != 'java'):
    trace = run / 'trace.jsonl'
    if not trace.exists():
        continue
    status = json.load(open(run / 'status.json')) if (run / 'status.json').exists() else {}
    out.append('## Real server run `%s` (%s)\n' % (run.name, status.get('status', 'no status')))
    out.append('| boundary | tick | live effects | carrier scheduled fluid ticks | durable owed (C / N / R) | durable lamps |')
    out.append('|---|---:|---|---:|---|---|')
    for line in open(trace):
        d = json.loads(line)
        if 'liveEffects' not in d:
            out.append('| %s | | %s | | | |' % (d['label'], json.dumps({k: v for k, v in d.items() if k != 'label'})[:300]))
            continue
        live = ', '.join('%s %s' % (k, v.replace('redstone_lamp ', '')) for k, v in d['liveEffects'].items() if k[0] == 'b')
        dur = d.get('durableCubes', {})
        owed = ' / '.join((v if isinstance(v, str) else ','.join(o.split()[1].split('@')[0] + ' ' + o.split()[0] + ' ' + o.split()[-1] for o in v['owed']) or '-') for v in dur.values())
        lamps = ' '.join(b.replace('redstone_lamp lit=', '') for v in dur.values() if not isinstance(v, str) for b in v['blocks'])
        out.append('| %s | %s | %s | %s | %s | %s |' % (d['label'], d.get('tick'), live, d.get('carrierScheduledFluidTicks'), owed, lamps))
    out.append('')
# Kill + restart pairs: what the death left, and what the restart did with it.
def trace(name):
    f = BASE / name / 'trace.jsonl'
    return [json.loads(l) for l in open(f)] if f.exists() else []

def owed_text(d):
    return ' / '.join((v if isinstance(v, str) else (', '.join(o.split()[1].split('@')[0] + ' ' + o.split()[0] + ' d' + o.split()[-1].lstrip('d') for o in v['owed']) or 'none')) for v in d.get('durableCubes', {}).values())

pairs = [p.name[:-len('-restart')] for p in sorted(BASE.iterdir()) if p.is_dir() and p.name.endswith('-restart') and (BASE / p.name[:-len('-restart')]).is_dir()]
if pairs:
    out.append('## Real server: death, then restart on the same directory\n')
    out.append('Lamps b0 b1 b4 b5 show `1` lit (tick not yet run) / `0` out (tick ran). Water f0 f2 are checked in the trace itself. `cF` = fluid ticks scheduled in the vanilla carrier chunks.\n')
    for name in pairs:
        before, after = trace(name), trace(name + '-restart')
        if not before or not after:
            continue
        killed = (BASE / name / 'killed.json')
        out.append('### %s (%s)\n' % (name, killed.read_text() if killed.exists() else 'not killed'))
        last = [d for d in before if 'liveEffects' in d][-1]
        out.append('* Last boundary reached before death: `%s`, tick %s, carrier fluid ticks %s, lamps %s.' % (last['label'], last['tick'], last['carrierScheduledFluidTicks'], ''.join('1' if 'lit=true' in v else '0' for k, v in last['liveEffects'].items() if k[0] == 'b')))
        out.append('* Disk the restart found (cube regions, owed ticks C / N / R): %s' % owed_text(next(d for d in after if d['label'] == 'disk-on-arrival')))
        for d in after:
            if d['label'] in ('verify.adopted', 'verify.t1', 'verify.t2', 'verify.t3', 'verify.t4', 'verify.t5', 'verify.t6', 'verify.closed') and 'liveEffects' in d:
                out.append('  * %s: lamps %s, carrier fluid ticks %s, disk owed %s' % (d['label'], ''.join('1' if 'lit=true' in v else '0' for k, v in d['liveEffects'].items() if k[0] == 'b'), d['carrierScheduledFluidTicks'], owed_text(d)))
        out.append('')
(BASE / 'FAULT-TABLES.md').write_text('\n'.join(out) + '\n')
print('wrote', BASE / 'FAULT-TABLES.md')
