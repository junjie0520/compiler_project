"""Additional function-level tests. Use the directory produced by compare_v5.py."""
import ctypes as ct
import json
import os
import sys
import time
from statistics import median
from compare_v5 import WORK, ROOT, JARS, CPU, run, orders, simd

sys.path.insert(0,str(ROOT/'src/test'))
import vectorize
import reductions


def modules(suite,source):
    libs = {}
    for v,jar in JARS.items():
        name = suite+'-'+v
        ir = simd.compile_spl(WORK,jar,name,source)
        libs[v] = simd.build(WORK,name,ir)
    return libs


def reduction_source():
    # Take the same SPL template as the original regression test.
    src = ''.join(f"""int {name}(int n, int x) {{
        int i=0; int s=x; int t=1;
        while(i<n) {{ {step} i=i+1; }}
        return s+t*13+i;
    }}\n""" for name,step in reductions.CASES.items())
    return src + """
    int bump(int a[2], int b[2]) {a[0]=a[0]+1; return b[0];}
    int aliasCase(int n, int x) {
        int a[2]; int b[2]; int i=0; int s=0; a[0]=x; b[0]=n;
        while(i<n){s=s+bump(a,a); s=s+bump(a,b); i=i+1;} return s+a[0];
    }
    int main0(){return 0;}
    """


def main():
    os.sched_setaffinity(0,{CPU})
    c = WORK/'extra.c'
    c.write_text("""
    void vec(int (*fn)(int*,int*,int,int),int*a,int*b,int n,int reps){
        while(reps--) fn(a,b,n,17);
    }
    void red(int (*fn)(int,int),int*a,int*b,int n,int reps){
        while(reps--) fn(n,17);
    }
    void merge(int (*fn)(int*,int*,int),int*a,int*b,int n,int reps){
        while(reps--) fn(a,b,n);
    }
    """)
    so = c.with_suffix('.so')
    run.run('clang-19','-O0','-shared','-fPIC',c,'-o',so)
    wrapper = ct.CDLL(str(so))
    src = (WORK/'workloads/local-baseline/bench/workloads/filters/program.spl').read_text()
    combine = src[src.index('int combine'):src.index('int main0')]+'int main0(){return 0;}\n'
    tests = [('vec',vectorize.source(),[*vectorize.CASES,*vectorize.FALLBACK],127),
             ('red',reduction_source(),[*reductions.CASES,'aliasCase'],2048),
             ('merge',combine,['same','disjoint'],8192)]
    results = {}
    for label,source,names,n in tests:
        libs = modules(label,source)
        batch = getattr(wrapper,label)
        batch.argtypes = [ct.c_void_p]*3+[ct.c_int]*2
        batch.restype = None
        for name in names:
            funcs = {v:getattr(lib,'combine' if label=='merge' else name) for v,lib in libs.items()}
            size = max(256,n)
            buf = ct.c_int*(size*2)
            data = buf(*((i*991%173-86) for i in range(2*size)))
            def args(a):
                return a, ct.byref(a,0 if name=='same' else 4*size)
            checks = {}
            for v,f in funcs.items():
                a = buf.from_buffer_copy(data)
                par = {'vec':(*args(a),n,17),'red':(n,17),'merge':(*args(a),n)}[label]
                checks[v] = (f(*par),bytes(a))
            valid = [v for v in funcs if checks[v]==checks['V4']]
            t = {v:[] for v in valid}
            reps = max(128,524288//n)
            for i,order in enumerate(orders(valid,5)):
                for v in order:
                    a = buf.from_buffer_copy(data)
                    params = funcs[v],*args(a),n,reps
                    start = time.thread_time_ns()
                    batch(*params)
                    dt = time.thread_time_ns()-start
                    if i>=6:
                        t[v].append(dt/reps)
            results[name]=dict(suite=label,n=n,reps=reps,ns=t)
            print(label,name,*(f'{v} {median(s):.2f}' for v,s in t.items()),flush=True)
        (WORK/'extra.json').write_text(json.dumps(results,indent=1))


if __name__=='__main__':
    main()
