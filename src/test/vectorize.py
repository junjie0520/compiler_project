"""Differential tests for the default pipeline against unoptimized SPL and V4-style loops."""
import ctypes as ct
from pathlib import Path
import random
import subprocess as sp
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAR = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else ROOT / 'target/project.jar'
CASES = {
    'chain': 's=s+(i-x)%3+(i-x)%(-8)-(i-x)%97;',
    'quotients': 's=s+(i-x)/3+(i-x)/(-13);',
    'indexSum': 's=s+i;',
    'sumArray': 's=s+a[i];',
    'innerProduct': 's=a[i]*b[i]+s;',
    'scaled': 's=s+(a[i]*x-i)%97;',
    'fill': 'b[i]=i*x+3;',
    'inPlace': 'a[i]=a[i]+x;',
    'copyAdd': 'b[i]=a[i]+b[i];',
    'mixed': 'b[i]=a[i]-x; s=s+b[i];',
    'powerTwo': 's=s+a[i]%16;',
    'twoLoops': 's=s+a[i];',
    'fixed': 's=s+a[i];',
    'fixedAlias': 'b[i]=a[i]+x; s=s+b[i];',
    'fixedTail': 's=s+a[i];',
    'combine': 'a[i]=a[i]+b[i]; s=s+a[i];',
    'dense': 's=s+(i-x)%13+(i-x)%17+(i-x)%19+(i-x)%23+(i-x)%31;',
}
FALLBACK = {
    'intermediate': 's=s+a[i]; b[i]=s; s=s+7;',
    'reverse': 's=a[i]-s;',
    'prefixSum': 's=s+a[i]; b[i]=s;',
    'previous': 'a[i+1]=a[i]+x;',
    'recurrence': 's=s*3+a[i];',
    'variableRem': 's=s+a[i]%x;',
    'stride': 's=s+a[i*2];',
    'small': 's=s+a[i];',
    'doubleUse': 's=s+s+a[i];',
}


def source():
    result = []
    for name, step in {**CASES, **FALLBACK}.items():
        bound = {'fixed': '48', 'fixedAlias': '32', 'fixedTail': '55', 'small': '12'}.get(name, 'n')
        extra = 'i=0; while(i<n){s=s+b[i]; i=i+1;}' if name == 'twoLoops' else ''
        result.append(f"""int {name}(int a[256], int b[256], int n, int x) {{
            int i=0; int s=x;
            while(i<{bound}) {{ {step} i=i+1; }}
            {extra}
            return s+i;
        }}""")
    result.append('''int three(int a[256], int b[256], int c[256], int n) {
        int i=0; int s=13;
        while(i<n) { c[i]=a[i]+b[i]; s=s+c[i]; i=i+1; }
        return s+i;
    }''')
    return '\n'.join(result) + '\nint main0(){return 0;}\n'


def build(work, label, flags):
    path = work / (label+'.ll')
    cp = f'{JAR}:{ROOT}/libs/antlr-4.13.2-complete.jar'
    ir = sp.check_output(['java','-Xmx128m',*flags,'-cp',cp,'Main','--emit-ir',work/'test.spl'], text=True)
    path.write_text(ir)
    sp.run(['opt-19','-passes=verify','-disable-output',path],check=True)
    so = path.with_suffix('.so')
    sp.run(['clang-19','-Wno-override-module','-O0','-shared','-fPIC',path,'-o',so],check=True)
    for name in [*CASES,*FALLBACK]:
        body = ir.split(f'define i32 @{name}(',1)[1].split('}',1)[0]
        if name == 'indexSum' and label in ('auto', 'off'):
            assert 'ashr i64' in body and 'phi i32' not in body
            continue
        assert ('<4 x i32>' in body) == (label in ('auto', 'vector') and name in CASES), (label,name)
        if label == 'auto' and name == 'copyAdd':
            assert 'icmp ule ptr' in body and 'icmp eq ptr' in body and 'align 4' in body
        if label == 'auto' and name == 'fixed':
            # 48 is divisible by 16. No alias guard or grouped fallback for a read-only sum.
            assert 'icmp ule ptr' not in body and body.count('load i32,') <= 1
        if label == 'auto' and name == 'sumArray':
            assert 'and i32' in body and ', -4' in body
    if label == 'auto':
        body = ir.split('define i32 @three(',1)[1].split('}',1)[0]
        assert body.count('icmp eq ptr') == 2
    return ct.CDLL(str(so))


def test():
    rng = random.Random(2026)
    array = ct.c_int32*528
    count = 0
    with tempfile.TemporaryDirectory() as directory:
        work = Path(directory)
        (work/'test.spl').write_text(source())
        libs = [build(work,'base',['-Dspl.opt=none']),build(work,'off',['-Dspl.disableVector=true']),
                build(work,'auto',[]),build(work,'vector',['-Dspl.disablePeriodic=true'])]
        for name in [*CASES,*FALLBACK]:
            funcs = [getattr(lib,name) for lib in libs]
            for fn in funcs:
                fn.argtypes = [ct.c_void_p,ct.c_void_p,ct.c_int32,ct.c_int32]
                fn.restype = ct.c_int32
            for n in [-2**31,-1,*range(67),95,96,97,127]:
                x = rng.choice([-2**31,2**31-1,17,-97,3])
                data = array(*(rng.getrandbits(32) for _ in range(528)))
                for a,b in [(1,261),(1,1),(1,2),(2,1),(1,16),(1,33)]:
                    results = []
                    for fn in funcs:
                        buf = array.from_buffer_copy(data)
                        value = fn(ct.byref(buf,a*4),ct.byref(buf,b*4),n,x)
                        results.append((value,bytes(buf)))
                    assert all(r == results[0] for r in results[1:]), (name,n,x,a,b)
                    count += 1
        # Equality with one source must not bypass a conflict with the other.
        for n in [-2**31,-1,0,1,3,4,7,15,16,31,32,33,47,63,64,65,127,128,255,256]:
            data = array(*(rng.getrandbits(32) for _ in range(528)))
            for a,b,c in [(1,1,1),(1,261,1),(1,261,261),(1,2,2),(2,1,2),
                          (2,1,1),(1,1,2),(1,3,2),(1,257,257)]:
                results = []
                for lib in libs:
                    buf = array.from_buffer_copy(data)
                    value = lib.three(*(ct.byref(buf,i*4) for i in (a,b,c)),n)
                    results.append((value,bytes(buf)))
                assert all(r == results[0] for r in results[1:]), (n,a,b,c)
                count += 1
    print(f'Passed {count} vector differential checks')


if __name__ == '__main__':
    test()
