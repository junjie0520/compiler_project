"""Run with python3 -B local-baseline/compare_v5.py NEW_OUTPUT_DIRECTORY."""
import concurrent.futures as cf
import hashlib
import itertools
import json
import os
from pathlib import Path
import random
from statistics import median
import subprocess as sp
import sys

import bench
import run
import simd_probe as simd

ROOT = run.ROOT
JARS = {'V4': ROOT/'target/project-day4-v4.jar', 'V5': ROOT/'target/project-day4-v5.jar',
        'ref': ROOT/'ref/CS323_project5-6/Project6/target/project.jar'}
LABELS = list(JARS)
WORK = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else None
CPU = min(os.sched_getaffinity(0))
RNG = random.Random(1219)


def discover(work=WORK):
    cases = {}
    for c in bench.discover_cases('diagnostics'):
        pairs = [*c.checks, (c.input, c.expected)]
        cases[c.id] = ('diagnostic', c.source, [(a.read_bytes(), b.read_bytes()) for a,b in pairs])
    for suite, revision in [('workloads','0021a0d'), ('legacy','bc5bdff')]:
        folder = work/suite
        folder.mkdir(exist_ok=True)
        archive = run.run('git','-C',ROOT,'archive',revision,'local-baseline/bench/workloads')
        run.run('tar','-x','-C',folder,stdin=archive)
        for src in sorted(folder.glob('local-baseline/bench/workloads/*/program.spl')):
            d = src.parent
            pairs = [(a.read_bytes(),a.with_suffix('.out').read_bytes()) for a in sorted(d.glob('checks/*.in'))]
            pairs.append(((d/'input.txt').read_bytes(),(d/'expected.txt').read_bytes()))
            cases[d.name] = (suite,src,pairs)
    for k,pairs in run.FIXTURES.items():
        cases[k] = ('fixture',run.CASES/(k+'.spl'),pairs)
    cases['smoke'] = ('fixture',ROOT/'src/test/resources/a/smoke.spl',
                      [(b'13\n',b'32\n78\n5\n'), (b'-13\n',b'32\n-78\n-5\n')])
    _,src,pairs = cases['matrix']
    trans = work/'matrix_T.spl'
    trans.write_text(src.read_text().replace('b[i][j]','b[j][i]').replace('b[k][j]','b[j][k]'))
    cases['matrix_T'] = ('extra',trans,pairs)
    return cases


def compile_one(job):
    name,src,v = job
    exe = WORK/(name+'-'+v)
    try:
        ll = run.compile_spl(JARS[v],src,exe,jvm_options=('-XX:-UsePerfData','-XX:ActiveProcessorCount=1'))
        return name,v,{'vector':'<4 x i32>' in ll.read_text(),'sha':hashlib.sha256(ll.read_bytes()).hexdigest()}
    except Exception as exc:
        print(name,v,exc,flush=True)
        return name,v,{'error':str(exc)}


def orders(keys, repeats):
    for _ in range(repeats):
        perms = list(itertools.permutations(keys))
        RNG.shuffle(perms)
        yield from perms


def timed(name, inputs, info):
    valid = []
    for v in LABELS:
        if 'error' in info[v]:
            continue
        try:
            for x,y in inputs:
                run.check(WORK/(name+'-'+v),x,y)
            valid.append(v)
        except Exception as exc:
            info[v]['error'] = str(exc)
            print(name,v,exc,flush=True)
    samples = {v:[] for v in valid}
    x,y = inputs[-1]
    for i,order in enumerate(orders(valid,6 if len(valid)==3 else 18)):
        for v in order:
            ms = run.check(WORK/(name+'-'+v),x,y)['cpu_ms']
            if i>=6:
                samples[v].append(ms)
    return samples


def main():
    WORK.mkdir(parents=True)
    cases = discover()
    info = {k:{} for k in cases}
    jobs = [(k,src,v) for k,(_,src,_) in cases.items() for v in LABELS]
    with cf.ThreadPoolExecutor(4) as pool:
        for k,v,result in pool.map(compile_one,jobs):
            info[k][v] = result
    print('built',len(jobs),flush=True)
    os.sched_setaffinity(0,{CPU})
    result = {'cpu':CPU,'jars':{v:hashlib.sha256(p.read_bytes()).hexdigest() for v,p in JARS.items()},
              'clang':run.run('clang-19','--version').decode().splitlines()[0],'cases':{}}
    for name,(suite,_,inputs) in cases.items():
        samples = timed(name,inputs,info[name])
        row = dict(suite=suite,inputs=len(inputs),build=info[name],ms=samples)
        result['cases'][name] = row
        (WORK/'results.json').write_text(json.dumps(result,indent=1))
        print(name,*(f'{v} {median(t):.3f}' for v,t in samples.items()),info[name]['V5'].get('vector'),
              info[name]['V4'].get('sha')==info[name]['V5'].get('sha'),flush=True)


if __name__ == '__main__':
    main()
