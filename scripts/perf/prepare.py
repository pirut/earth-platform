#!/usr/bin/env python3
"""Compile with the checked, agent-downloaded inputs; export the existing test runtime."""
import json,os,pathlib,subprocess
P=pathlib.Path
root=P(__file__).resolve().parents[2]
out=P.home()/'.t3/status-reports/earth-on-chunks3/baseline/perf'
out.mkdir(parents=True,exist_ok=True)
env=os.environ.copy();env['JAVA_HOME']='/opt/homebrew/opt/openjdk@21';env['EARTH_PERF_CLASSPATH']=str(out/'classpath.txt')
inputs=P.home()/'.cache/earth-platform-1.21.1-inputs'
for key,name in {'IRIS_JAR':'iris-neoforge-1.8.14-beta.1+mc1.21.1.jar','SODIUM_JAR':'sodium-neoforge-0.8.12-beta.1+mc1.21.1.jar','SHADER_PACK':'photon_v1.3b.zip'}.items():env['EARTH_INSTALLED_'+key]=str(inputs/name)
env['EARTH_BUG_COURIER_JAR']=str(inputs/'bugcourier-neoforge-1.21.1-0.1.0.jar')
gradle=next((P.home()/'.gradle/wrapper/dists/gradle-9.2.1-bin').glob('*/gradle-9.2.1/bin/gradle'))
cmd=[str(gradle),'--no-daemon','--max-workers=2','--console=plain','-I',str(root/'scripts/perf/export-classpath.gradle'),'perfClasspath']
(out/'prepare-command.json').write_text(json.dumps(cmd,indent=2)+'\n')
with (out/'prepare.log').open('w') as log:
    r=subprocess.run(cmd,cwd=root/'minecraft',env=env,stdout=log,stderr=subprocess.STDOUT)
raise SystemExit(r.returncode)
