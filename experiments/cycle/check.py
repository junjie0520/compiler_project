"""Run after make build. An optional JAR path overrides target/project.jar."""
from pathlib import Path
import ctypes as ct
import subprocess as sp
import tempfile
import sys
import random

root = Path(__file__).resolve().parents[2]
cases = {
    'fixedPoint': 'x=(x*x+1)%256;',
    'transient': 'x=(x*2+1)%256; s=s+x;',
    'mixedMod': 'x=(x*31+17)%10007; s=(s+x%101)%10007;',
    'negative': 'x=(x*37-13)%131; s=(s+x%17)%101;',
    'noHit': 'x=(x+1)%10000019; s=s+x;',
    'wrapping': 'x=(x*65537+1)%99991; s=s+x*1234567;',
    'invariantTerm': 'x=(x*x+1)%257; s=(s+y%17)%101;',
    'invariantState': 's=s+x; x=y%97;',
    'lateNegative': 'x=(x-1)%113; s=(s+x%17)%101;',
    'largeMod': 'x=(x*3+1)%11; s=(s+x%5)%2147483642;',
    'constantTerm': 'x=(x*7+1)%29; s=s+2147483647;',
    'periodBoundary': 'x=(x+1)%1024; s=s+x;',
    'afterBudget': 'x=(x+1)%1025; s=s+x;',
    'indexDependent': 'x=(x+i)%131; s=s+x;',
    'feedback': 'x=(x+s)%131; s=s+x;',
    'indexInSum': 'x=(x*7+1)%31; s=s+i;',
    'unsafeMod': 'x=(x*7+1)%31; s=(s+x%101)%2147483647;',
    'observedSum': 's=s+x; x=(x+s)%131;',
    'twice': 'x=(x+1)%131; s=s+s+x;',
}
rejected = {'indexDependent','feedback','twice','indexInSum','unsafeMod','observedSum'}
rng = random.Random(73019)
for j in range(20):
    a,b,m,d = rng.randrange(1,10000), rng.randrange(1,999), rng.randrange(2,32768), rng.randrange(2,999)
    update = f'x=(x*{a}+{b})%{m};'
    term = [f's=s+x%{d};',f's=(s+x%{d})%10007;', 's=x+s;', 's=s+x*x;'][j%4]
    cases[f'random{j}'] = update + term
src = ''.join(f'int {k}(int n,int x,int y){{int i=0;int s=7;while(i<n){{{body} i=i+1;}}return x+s*31+i;}}\n'
              for k,body in cases.items()) + 'int main0(){return 0;}\n'

def build(folder, probe):
    jar = Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else root/'target/project.jar'
    cp = f"{jar}:{root}/libs/*"
    ll = folder/('probe.ll' if probe else 'plain.ll')
    args = [] if probe else ['-Dspl.opt=none']
    ir = sp.check_output(['java',*args,'-cp',cp,'Main','--emit-ir',folder/'test.spl'],text=True)
    ll.write_text(ir)
    sp.run(['opt-19','-passes=verify','-disable-output',ll],check=True)
    so = ll.with_suffix('.so')
    sp.run(['clang-19','-Wno-override-module','-O0','-shared','-fPIC',ll,'-o',so],check=True)
    if probe:
        for k in cases:
            body = ir.split(f'define i32 @{k}(',1)[1].split('}',1)[0]
            assert ('sdiv i32' in body) == (k not in rejected),k
    return ct.CDLL(str(so))

with tempfile.TemporaryDirectory() as d:
    folder = Path(d)
    (folder/'test.spl').write_text(src)
    base, fast = build(folder,False), build(folder,True)
    count = 0
    for name in cases:
        for n in [-2**31,-1,0,1,2,32767,32768,32769,65535,65536,65537,900003]:
            for x in [-2**31,-17,0,1,13,2**31-1]:
                y = rng.randrange(-2**31,2**31)
                expected = getattr(base,name)(n,x,y)
                actual = getattr(fast,name)(n,x,y)
                assert actual == expected,(name,n,x,y,actual,expected)
                count += 1
    # Independent formulas for large trip counts, where a scalar oracle would be slow.
    for n in [32768,32769,65536,65537,2**31-2,2**31-1]:
        for m,name in [(1024,'periodBoundary'),(1025,'afterBudget')]:
            q,r = divmod(n,m)
            total = 7 + q*m*(m-1)//2 + r*(r+1)//2
            assert getattr(fast,name)(n,0,0) == ct.c_int32(r+31*total+n).value
            count += 1
        # x follows 1,4,2,7,0 modulo 11. The contribution modulo 5 sums to 9.
        q,r = divmod(n,5)
        total = (7+9*q+sum([1,4,2,2,0][:r]))%2147483642
        assert fast.largeMod(n,0,0) == ct.c_int32([0,1,4,2,7][r]+31*total+n).value
        count += 1
        total = 7 + 2**31-1 + (n-1)*(-11)
        assert fast.invariantState(n,2**31-1,-11) == ct.c_int32(-11+31*total+n).value
        count += 1
    print('Cycle differential checks passed',count)
