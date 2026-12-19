"""Run after make build. Compare generated native functions with spl.opt=none."""
import ctypes
from pathlib import Path
import random
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAR = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else ROOT / 'target/project.jar'
CP = f"{JAR}:{ROOT}/libs/antlr-4.13.2-complete.jar"

CASES = {
    'periodic': 's=s+(i%5-x)*(i%7);',
    'choices': 'if(i%4<2){s=s+i%3;}else{s=s-i%5;}',
    'twoTerms': 's=s+(i%11-x)/7+(i%11-x)%(-13);',
    'twice': 's=s+s+i%7;',
    'rawIndex': 's=s+i+i%5;',
    'shifted': 's=s+(i+1)%5;',
    'constant': 's=s+x;',
    'guarded': 'if(x!=0){s=s+i/x;}else{s=s+4;}',
    'unsafe': 's=(s*65537+i%7)%100003;',
    'nonlinear': 's=(s*s+i%5)%97;',
    'coupled': 's=(s*7+i%11)%991; t=(t+s)%991;',
    'multiPeriod': 's=(s*3+i%5+i%7)%239; t=(t*2+s)%239;',
    'noForcing': 's=(s*13+19)%101;',
}
for k in (3, 6, 13, 31, 33, 64, 127):
    CASES[f'phase{k}'] = f's=(s*19+i%{k})%1009; t=(t+s)%1009;'


def build(directory, optimize):
    name = 'fast' if optimize else 'base'
    ll = directory / (name + '.ll')
    so = directory / (name + '.so')
    args = [] if optimize else ['-Dspl.opt=none']
    ir = subprocess.check_output(['java', '-Xmx128m', *args, '-cp', CP, 'Main', '--emit-ir',
                                  directory / 'test.spl'], text=True, timeout=30)
    ll.write_text(ir)
    subprocess.run(['opt-19', '-passes=verify', '-disable-output', ll], check=True)
    subprocess.run(['clang-19', '-Wno-override-module', '-shared', '-fPIC', '-O0', ll, '-o', so], check=True)
    if optimize:
        def body(fn):
            return ir.split(f'define i32 @{fn}(', 1)[1].split('}', 1)[0]
        assert 'srem i64' in body('coupled')
        assert 'srem i64' not in body('unsafe') + body('nonlinear')
        assert 'select i1' in body('choices')
        assert 'call i32 @bump' not in body('aliasCase')
    return ctypes.CDLL(str(so))


def source_text():
    source = ''.join(f"""int {name}(int n, int x) {{
        int i=0; int s=x; int t=1;
        while(i<n) {{ {step} i=i+1; }}
        return s+t*13+i;
    }}\n""" for name, step in CASES.items())
    source += """
    int bump(int a[2], int b[2]) {a[0]=a[0]+1; return b[0];}
    int aliasCase(int n, int x) {
        int a[2]; int b[2]; int i=0; int s=0; a[0]=x; b[0]=n;
        while(i<n){s=s+bump(a,a); s=s+bump(a,b); i=i+1;} return s+a[0];
    }
    int main0(){return 0;}
    """
    return source


def test():
    source = source_text()
    rng = random.Random(146)
    count = 0
    with tempfile.TemporaryDirectory() as tmp:
        directory = Path(tmp)
        (directory / 'test.spl').write_text(source)
        base, fast = build(directory, False), build(directory, True)
        for name in [*CASES, 'aliasCase']:
            for n in [-2147483648, -1, *range(140), 511, 999, 2048]:
                for x in [-2147483648, -1, 0, 1, 99, 990, 991, 2147483647, rng.randrange(991)]:
                    a = getattr(base, name)(n, x)
                    b = getattr(fast, name)(n, x)
                    assert a == b, (name, n, x, a, b)
                    count += 1
    print(f'Passed {count} differential checks')


if __name__ == '__main__':
    test()
