"""Run after compare_v5.py, passing the same output directory."""
import ctypes as ct
import json
import os
from statistics import median
import time

from compare_v5 import CPU, JARS, LABELS, WORK, orders, run, simd, timed, compile_one, bench


def calls():
    case = next(c for c in bench.discover_cases('diagnostics') if c.id == 'calls')
    blocks = case.source.read_text().strip().split('\n\n')
    path = WORK/'reordered.spl'
    path.write_text('\n\n'.join(blocks[i] for i in [2,1,3,0])+'\n')
    info = {v:compile_one(('reordered',path,v))[2] for v in LABELS}
    pairs = [(a.read_bytes(),b.read_bytes()) for a,b in [*case.checks,(case.input,case.expected)]]
    return dict(ms=timed('reordered',pairs,info),build=info,inputs=len(pairs))


def main():
    os.sched_setaffinity(0,{CPU})
    result = {'reordered':calls(),'kernels':{}}
    # One native call per iteration. Avoid timing Python dispatch for short loops.
    wrapper = WORK/'batch.c'
    wrapper.write_text("""
    typedef int (*kernel)(int*,int*,int*,int);
    void batch(kernel f, int *a, int *b, int *c, int n, int reps) {
        while (reps-- > 0) f(a,b,c,n);
    }
    """)
    so = wrapper.with_suffix('.so')
    run.run('clang-19','-O0','-fPIC','-shared',wrapper,'-o',so)
    batch = ct.CDLL(str(so)).batch
    batch.argtypes = [ct.c_void_p]*4+[ct.c_int]*2
    batch.restype = None
    libs = {}
    for v,jar in JARS.items():
        ir = simd.compile_spl(WORK,jar,'kernels-'+v,simd.spl())
        libs[v] = simd.build(WORK,'kernels-'+v,ir)
    rng = simd.random.Random(20261218)
    arr = ct.c_int32*(simd.N+1)
    x,y = [[ct.c_int32(rng.getrandbits(32)).value for _ in range(simd.N)] for _ in range(2)]
    x[:4] = [-2**31,2**31-1,-97,-16]
    a,b,c = arr(0,*x),arr(0,*y),arr()
    args = tuple(ct.byref(buf,4) for buf in (a,b,c))
    for op in simd.OPS:
        vals = x
        if op == 'dot':
            vals = [i*j for i,j in zip(x,y)]
        if op.startswith('rem'):
            d = int(op[3:])
            vals = [v%d if v>=0 else -(-v%d) for v in x]
        for n in [15,31,32,47,63,64,127,255,1024,8191,65535]:
            k = f'{op}-{n}'
            valid = {}
            for v,lib in libs.items():
                f = getattr(lib,op)
                ct.memset(c,0,ct.sizeof(c))
                actual = f(*args,n)
                correct = actual == ct.c_int32(sum(vals[:n])).value
                if op == 'update':
                    correct = actual == 0 and bytes(c)==bytes(arr(0,*(i+j for i,j in zip(x[:n],y[:n]))))
                if correct:
                    valid[v] = f
                else:
                    print('wrong answer',k,v,flush=True)
            reps = max(1,1048576//n)
            samples = {v:[] for v in valid}
            for r,order in enumerate(orders(tuple(valid),5)):
                for v in order:
                    t = time.thread_time_ns()
                    batch(valid[v],*args,n,reps)
                    elapsed = time.thread_time_ns()-t
                    if r>=6:
                        samples[v].append(elapsed/reps)
            result['kernels'][k] = dict(ns=samples,reps=reps)
            print(k,*(f'{v} {median(t):.2f}' for v,t in samples.items()),flush=True)
    (WORK/'kernels.json').write_text(json.dumps(result,indent=1))


if __name__ == '__main__':
    main()
