"""Recheck short programs with CPU timing inside the native process."""
from compare_v5 import WORK, LABELS, CPU, discover, orders, run
import json
import os
import subprocess as sp
from statistics import median
from hashlib import sha256

data = json.loads((WORK/'results.json').read_text())
cases = discover()
rt = WORK/'clock.c'
rt.write_text('#include <time.h>\n'+run.RUNTIME.read_text().replace('return main0();', '''
  struct timespec a, b;
  clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &a);
  int result = main0();
  clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &b);
  fprintf(stderr,"%lld", (b.tv_sec-a.tv_sec)*1000000000LL + b.tv_nsec-a.tv_nsec);
  return result;
'''))
run.run('clang-19','-O0','-c',rt,'-o',WORK/'clock.o')
os.sched_setaffinity(0,{CPU})
for name,row in data['cases'].items():
    keys = [v for v in LABELS if 'error' not in row['build'][v]]
    for v in keys:
        exe = WORK/(name+'-'+v)
        text = exe.with_suffix('.text')
        run.run('objcopy','-j','.text','-O','binary',exe,text)
        row['build'][v]['sha'] = sha256(exe.with_suffix('.ll').read_bytes()).hexdigest()
        row['build'][v]['text_sha'] = sha256(text.read_bytes()).hexdigest()
    if row['suite']=='fixture' or min(map(median,row['ms'].values()))>5:
        continue
    x,y = cases[name][2][-1]
    bins = {v:WORK/('clock-'+name+'-'+v) for v in keys}
    for v in keys:
        run.run('clang-19','-O0',WORK/(name+'-'+v+'.ll'),WORK/'clock.o','-o',bins[v])
    samples = {v:[] for v in keys}
    for i,order in enumerate(orders(keys,11 if len(keys)==3 else 33)):
        for v in order:
            res = sp.run([bins[v]],input=x,capture_output=True,check=True,timeout=30)
            assert res.stdout==y
            if i>=6:
                samples[v].append(int(res.stderr)/1e6)
    row['main_ms'] = samples
    print(name,*(f'{v} {median(t):.4f}' for v,t in samples.items()),flush=True)
(WORK/'recheck.json').write_text(json.dumps(data,indent=1))

# More pairs for marginal changes around the noise floor.
repeat = {}
for name in ('filters','graph_routes','const_branch','diamond'):
    x,y = cases[name][2][-1]
    t = {v:[] for v in LABELS}
    for i,order in enumerate(orders(LABELS,41)):
        for v in order:
            res = sp.run([WORK/('clock-'+name+'-'+v)],input=x,capture_output=True,check=True,timeout=30)
            assert res.stdout==y
            if i>=6:
                t[v].append(int(res.stderr)/1e6)
    repeat[name] = t
    print(name,*(f'{v} {median(s):.5f}' for v,s in t.items()),flush=True)
(WORK/'repeat.json').write_text(json.dumps(repeat,indent=1))
