"""Summarize a qa-load.py result directory without starting any services."""
from pathlib import Path
from statistics import mean
import csv
import json
import sys

root=Path(sys.argv[1])
def stream(file):
    return [json.loads(s) for s in (root/file).read_text().splitlines()]

def describe(values):
    return [round(v,2) for v in (min(values),max(values),mean(values[:12]),mean(values[-12:]))]

summary={'order':['min','max','first12mean','last12mean']}
beats=stream('heartbeat.jsonl')
for field in ('mono','wall'):
    summary['maxGap_'+field]=round(max(b[field]-a[field] for a,b in zip(beats,beats[1:])),3)
samples=stream('resources.jsonl')
for phase in ('soak30','idle'):
    rows=[r for r in samples if r['phase']==phase]
    if not rows:
        continue
    part=summary[phase]={'samples':len(rows)}
    for key in ['cpu','ram','availableMB','apiMB','workerMB','connections','mysqlRunning','queued','running','oldestReadyMs','containers','temp','logs']:
        part[key]=describe([r[key] for r in rows if key in r])
    for jvm in ['worker','api']:
        with (root/(jvm+'.csv')).open() as f:
            series=[r for r in csv.DictReader(f) if rows[0]['wall']<=int(r['epochMs'])/1000<=rows[-1]['wall']]
        if not series:
            continue
        sub=part[jvm]={}
        for key in ('heap','nonHeap','postGC','collections','gcMs','threads','nativeCommittedKiB','nmtCommittedKiB','otherCommittedKiB','active','idle','pending'):
            values=[int(r[key]) for r in series if key in r and int(r[key])>=0]
            if values:
                sub[key]=describe(values)
        sub['gcEvents']=[[int(b['collections']),int(b['postGC'])] for a,b in zip(series,series[1:]) if a['collections']!=b['collections']]
docker=stream('docker.jsonl')
summary['dockerSamples']=len(docker)
summary['dockerErrors']=sum('error' in r for r in docker)
summary['dockerMaxCpu']=max((float(x['CPUPerc'].rstrip('%')) for r in docker for x in r.get('stats',[]) if x['CPUPerc'].endswith('%')),default=None)
print(json.dumps(summary))
