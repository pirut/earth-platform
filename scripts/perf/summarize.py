#!/usr/bin/env python3
"""Extract benchmark evidence without mistaking Java exit zero for completed coverage."""
import argparse,json,pathlib,re,statistics
p=argparse.ArgumentParser();p.add_argument('directory',type=pathlib.Path);a=p.parse_args()
rows=[]
invocation=json.loads((a.directory/'invocation.json').read_text())
for run in sorted(a.directory.glob('*-*')):
    if not run.is_dir():continue
    stdout=(run/'stdout.log').read_text(errors='replace') if (run/'stdout.log').exists() else ''
    stderr=(run/'time-stderr.log').read_text(errors='replace') if (run/'time-stderr.log').exists() else ''
    row={'run':run.name,'mode':invocation.get('mode'),'timingUsable':False}
    row['finiteNumerics']=not bool(re.search(r'\b(?:NaN|Infinity)\b',stdout))
    if (run/'metrics.json').exists():row.update(json.loads((run/'metrics.json').read_text()))
    rss=re.search(r'(\d+)\s+maximum resident set size',stderr)
    if rss:row['maxRssBytes']=int(rss[1])
    rate=re.search(r'cubes: (\d+) in ([\d.]+) ms on (\d+) threads = ([\d.]+) cubes/s',stdout)
    if rate:row.update(cubes=int(rate[1]),cubesPerSecond=float(rate[4]))
    arrival=re.search(r'arrived ([\d.]+) s .*?; cubes all made ([-\d.]+) s; far data fetched ([-\d.]+) s; far all made ([\d.]+) s \((\d+) failures\)',stdout)
    if arrival:row.update(arrivalSeconds=float(arrival[1]),nearSeconds=float(arrival[2]),farDataSeconds=float(arrival[3]),farEndSeconds=float(arrival[4]),farFailures=int(arrival[5]))
    coverage=re.search(r'far drawn 100%:\s+([-\d.]+) s, in view\s+([-\d.]+) s',stdout)
    if coverage:row.update(far100Seconds=float(coverage[1]),view100Seconds=float(coverage[2]))
    tick=re.search(r'tick stand-in \((\d+) ticks\): starts late p50 ([\d.]+) ms, p95 ([\d.]+) ms, p99 ([\d.]+) ms, most ([\d.]+) ms; ([\d.]+) ms of work took p50 ([\d.]+) ms, p95 ([\d.]+) ms, p99 ([\d.]+) ms, most ([\d.]+) ms',stdout)
    if tick:row.update(tickSamples=int(tick[1]),tickLateP95Ms=float(tick[3]),tickLateP99Ms=float(tick[4]),tickWorkP95Ms=float(tick[8]),tickWorkP99Ms=float(tick[9]))
    row['fingerprints']=[line.strip() for line in stdout.splitlines() if 'fingerprint' in line]
    row['workloadComplete']=(row.get('far100Seconds',-1)>=0 and row.get('nearSeconds',-1)>=0 and row.get('farDataSeconds',-1)>=0 and row.get('farFailures',1)==0) if 'FirstVisitBench' in run.name else ('fingerprint of everything:' in stdout and row.get('success',False))
    receipts=json.loads((a.directory/'results.json').read_text()) if (a.directory/'results.json').exists() else []
    receipt=next((r for r in receipts if run.name == f"{r['pair']:02}-{r['benchmark']}-{r['member']}"), {})
    machine_files=[run/'machine-before.json',run/'machine-after.json']
    load_ok=all(p.exists() and json.loads(p.read_text())['load'][0] <= invocation.get('loadCeiling',30) for p in machine_files)
    row['timingUsable']=bool(invocation.get('mode')=='old-vs-old' and row.get('success') and receipt.get('cacheUnchanged') and row['finiteNumerics'] and row['workloadComplete'] and load_ok)
    rows.append(row)
(a.directory/'summary.json').write_text(json.dumps(rows,indent=2)+'\n')
print(json.dumps(rows,indent=2))
