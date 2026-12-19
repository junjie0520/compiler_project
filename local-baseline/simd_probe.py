"""Isolated V4 vs handwritten LLVM kernels. No changes to the submission compiler."""
import argparse
import ctypes as ct
import json
import os
from pathlib import Path
import random
import re
import statistics
import subprocess as sp
import time

ROOT = Path(__file__).resolve().parents[1]
V = '<4 x i32>'
W = '<4 x i64>'
N = 65536
OPS = {'sum': 'a[i]', 'dot': 'a[i]*b[i]', 'update': 'a[i]+b[i]',
       'rem16': 'a[i]%16', 'rem97': 'a[i]%97'}
I32 = ct.c_int32


def spl():
    functions = []
    for name, expr in OPS.items():
        lhs = 'c[i]=' if name == 'update' else 's=s+'
        functions.append(f"""int {name}(int a[{N}], int b[{N}], int c[{N}], int n) {{
    int i=0; int s=0;
    while(i<n) {{ {lhs}{expr}; i=i+1; }}
    return s;
}}""")
    return '\n'.join(functions) + '\nint main0(){return 0;}\n'


def const(x, ty='i32'):
    return '<' + ', '.join([f'{ty} {x}']*4) + '>'


def horizontal(lines, values):
    """Use explicit shuffles and adds, without reduction intrinsics."""
    acc = values[0]
    for j, v in enumerate(values[1:]):
        lines.append(f'%merge{j} = add {V} {acc}, {v}')
        acc = f'%merge{j}'
    for j, order in enumerate([(2, 3, 0, 1), (1, 0, 3, 2)]):
        mask = '<' + ', '.join('i32 '+str(i) for i in order) + '>'
        lines.append(f'%swap{j} = shufflevector {V} {acc}, {V} poison, {V} {mask}')
        lines.append(f'%h{j} = add {V} {acc}, %swap{j}')
        acc = f'%h{j}'
    lines.append(f'%sum = extractelement {V} {acc}, i32 0')


def vector(name, unroll, multi, raw=False, scalar=False):
    width = 1 if scalar else 4
    step = width * unroll
    store = name == 'update'
    count = 0 if store else (unroll if multi else 1)
    lines = [f'define i32 @{name}(ptr %a, ptr %b, ptr %c, i32 %n) {{', 'entry:',
             f'%limit = and i32 %n, {-step}', f'%enough = icmp sge i32 %n, {step}',
             'br i1 %enough, label %loop, label %tail', 'loop:',
             '%i = phi i32 [0, %entry], [%next, %loop]']
    acc = [f'%acc{j}' for j in range(count)]
    last = [f'%out{j}' for j in range(unroll-count, unroll)]
    for a, v in zip(acc, last):
        lines.append(f'{a} = phi {V} [zeroinitializer, %entry], [{v}, %loop]')
    for j in range(unroll):
        # Each lane group uses a constant offset from the first address.
        for p in ('abc' if store else 'ab' if name == 'dot' else 'a'):
            base, offset = ('%'+p, '%i') if j == 0 else (f'%p{p}0', str(width*j))
            lines.append(f'%p{p}{j} = getelementptr i32, ptr {base}, i32 {offset}')
            if p != 'c':
                lines.append(f'%{p}{j} = load {V}, ptr %p{p}{j}, align 4')
        x = f'%a{j}'
        if store:
            lines += [f'%u{j} = add {V} {x}, %b{j}', f'store {V} %u{j}, ptr %pc{j}, align 4']
            continue
        if name == 'dot':
            lines.append(f'%v{j} = mul {V} {x}, %b{j}')
        elif name.startswith('rem'):
            d = int(name[3:])
            if raw:
                lines.append(f'%v{j} = srem {V} {x}, {const(d)}')
            else:
                lines.append(f'%sign{j} = ashr {V} {x}, {const(31)}')
                if d == 16:
                    lines += [f'%bias{j} = and {V} %sign{j}, {const(15)}',
                              f'%y{j} = add {V} {x}, %bias{j}',
                              f'%prod{j} = and {V} %y{j}, {const(-16)}']
                else:
                    # Same signed reciprocal as V4, widened independently in each lane.
                    lines += [f'%wide{j} = sext {V} {x} to {W}',
                              f'%m{j} = mul {W} %wide{j}, {const(354224107, "i64")}',
                              f'%hi{j} = ashr {W} %m{j}, {const(35, "i64")}',
                              f'%q0_{j} = trunc {W} %hi{j} to {V}',
                              f'%q{j} = sub {V} %q0_{j}, %sign{j}',
                              f'%prod{j} = mul {V} %q{j}, {const(97)}']
                lines.append(f'%v{j} = sub {V} {x}, %prod{j}')
        value = x if name == 'sum' else f'%v{j}'
        k = j % count
        lines.append(f'%out{j} = add {V} {acc[k]}, {value}')
        acc[k] = f'%out{j}'
    lines += [f'%next = add i32 %i, {step}', '%more = icmp slt i32 %next, %limit',
              'br i1 %more, label %loop, label %reduce', 'reduce:']
    if not store:
        if scalar:
            lines.append(f'%sum = add i32 {acc[0]}, 0')
        else:
            horizontal(lines, acc)
    lines += ['br label %tail', 'tail:', '%t = phi i32 [0,%entry], [%next,%reduce], [%inc,%body]']
    if not store:
        lines.append('%s = phi i32 [0,%entry], [%sum,%reduce], [%r,%body]')
    lines += ['%left = icmp slt i32 %t, %n', 'br i1 %left, label %body, label %exit', 'body:',
              '%pa = getelementptr i32, ptr %a, i32 %t', '%x = load i32, ptr %pa, align 4']
    if store or name == 'dot':
        op = 'add' if store else 'mul'
        lines += ['%pb = getelementptr i32, ptr %b, i32 %t', '%y = load i32, ptr %pb, align 4',
                  f'%term = {op} i32 %x, %y']
    elif name.startswith('rem'):
        lines.append(f'%term = srem i32 %x, {name[3:]}')
    if store:
        lines += ['%pc = getelementptr i32, ptr %c, i32 %t', 'store i32 %term, ptr %pc, align 4']
    else:
        lines.append('%r = add i32 %s, ' + ('%x' if name == 'sum' else '%term'))
    lines += ['%inc = add i32 %t, 1', 'br label %tail', 'exit:', 'ret i32 '+('0' if store else '%s'), '}']
    ir = '\n'.join(lines) + '\n'
    if scalar:
        # Matched 16-element scalar loop, one accumulator and identical tail.
        assert not multi and not raw
        ir = ir.replace(V, 'i32').replace(W, 'i64').replace('zeroinitializer', '0')
        ir = re.sub(r'<i(?:32|64) (-?\d+), [^>]+>', r'\1', ir)
    return ir


def compile_spl(work, jar, name, source):
    path = work / (name + '.spl')
    path.write_text(source)
    cp = f"{jar}:{ROOT}/libs/antlr-4.13.2-complete.jar"
    return sp.check_output(['java', '-Xmx128m', '-cp', cp, 'Main', '--emit-ir', path], text=True)


def build(work, name, ir):
    ll = work / (name + '.ll')
    so = ll.with_suffix('.so')
    ll.write_text(ir)
    sp.run(['opt-19', '-passes=verify', '-disable-output', ll], check=True)
    cmd = ['clang-19', '-Wno-override-module', '-O0', '-fPIC', ll]
    sp.run(cmd + ['-shared', '-o', so], check=True)
    sp.run(cmd + ['-S', '-o', ll.with_suffix('.s')], check=True)
    return ct.CDLL(str(so))


def matrix_ir(ir, unroll):
    """Replace only the final dot-product block of V4's transposed 48x48 fixture."""
    if unroll:
        prefix, label, body = re.split(r'\n(bb\d+):\n(?=[^:]+$)', ir.rstrip())
        rows = re.findall(r'getelementptr \[48 x i32\], ptr (%t\d+), i32 0, i32 %t\d+', body)
        phis = re.findall(r'phi i32 \[ (\S+), %(bb\d+) \], \[ (\S+), %(bb\d+) \]', body)
        assert len(rows) == 2 and len(phis) == 2 and phis[0][0] == '0'
        initial, pre, result, back = phis[1]
        assert back == label and phis[0][1] == pre and 48 % (4 * unroll) == 0
        exit_block = re.search(r'br i1 .*label %(bb\d+)\n}', body)[1]
        lines = [prefix, label+':', f'%k = phi i32 [0,%{pre}], [%kn,%{label}]',
                 f'%acc = phi {V} [zeroinitializer,%{pre}], [%s{unroll-1},%{label}]']
        acc = '%acc'
        for j in range(unroll):
            for name, row in zip('ab', rows):
                base, offset = (row, '%k') if j == 0 else (f'%p{name}0', str(j*4))
                lines += [f'%p{name}{j} = getelementptr i32, ptr {base}, i32 {offset}',
                          f'%{name}{j} = load {V}, ptr %p{name}{j}, align 4']
            lines += [f'%m{j} = mul {V} %a{j}, %b{j}', f'%s{j} = add {V} {acc}, %m{j}']
            acc = f'%s{j}'
        lines += [f'%kn = add i32 %k, {4*unroll}', '%again = icmp slt i32 %kn, 48',
                  f'br i1 %again, label %{label}, label %reduce', 'reduce:']
        horizontal(lines, [acc])
        lines += [f'{result} = add i32 {initial}, %sum', f'br label %{exit_block}', '}']
        ir = '\n'.join(lines) + '\n'
    # Direct function ABI removes identical I/O overhead, preserving initialization.
    ir = ir.replace('@main0()', '@matrix(i32 %rounds)').replace('call i32 @read()', 'add i32 %rounds, 0')
    return re.sub(r'%t\d+ = call i32 @write\(i32 (%t\d+)\)\s+ret i32 0', r'ret i32 \1', ir)


def measure(cases, rounds, rng):
    samples = {k: [] for k in cases}
    keys = list(cases)
    for r in range(-2, rounds):
        rng.shuffle(keys)
        for k in keys:
            fn, args, reps = cases[k]
            start = time.thread_time_ns()
            for _ in range(reps):
                fn(*args)
            elapsed = time.thread_time_ns() - start
            if r >= 0:
                samples[k].append(elapsed / 1e6)
    med = {k: statistics.median(v) for k, v in samples.items()}
    print(' '.join(f'{k} {v:.3f}ms {med["scalar"]/v:.2f}x' for k,v in med.items()), flush=True)
    return samples


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--jar', type=Path, default=ROOT/'target/project-day4-v4.jar')
    parser.add_argument('--candidate', type=Path, help='Also benchmark an automatic vectorizer jar')
    parser.add_argument('--rounds', type=int, default=21)
    cfg = parser.parse_args()
    work = cfg.out.resolve()
    work.mkdir(parents=True, exist_ok=False)
    rng = random.Random(20261218)
    libs = {'scalar': build(work, 'scalar', compile_spl(work, cfg.jar, 'scalar', spl()))}
    if cfg.candidate:
        candidate = compile_spl(work, cfg.candidate, 'auto', spl())
        for name in OPS:
            body = candidate.split('@'+name+'(', 1)[1].split('}', 1)[0]
            assert 'load <4 x i32>' in body, name
        libs['auto'] = build(work, 'auto', candidate)
    for label, u, multi, raw in [('v1',1,False,False), ('v2',2,False,False),
                                 ('v4',4,False,False), ('multi',4,True,False), ('raw',1,False,True),
                                 ('raw4',4,False,True), ('s16',16,False,False),
                                 ('v8',8,False,False)]:
        libs[label] = build(work, label, '\n'.join(vector(k,u,multi,raw,label == 's16') for k in OPS
                            if (not raw or k.startswith('rem')) and (not multi or k != 'update')))
    src = (ROOT/'local-baseline/bench/c/matrix/program.spl').read_text()
    trans = src.replace('b[i][j]', 'b[j][i]').replace('b[k][j]', 'b[j][k]')
    mat = {}
    for tag, source in [('scalar',src), ('T',trans)]:
        ir = compile_spl(work, cfg.jar, 'matrix_'+tag, source)
        for u in ([0] if tag == 'scalar' else [0,1,4]):
            key = tag if not u else tag+'v'+str(u)
            fn = build(work, 'matrix_'+key, matrix_ir(ir,u)).matrix
            fn.argtypes = [I32]
            fn.restype = I32
            for rounds in [-1,0,1,2,80]:
                assert fn(rounds) == max(0,rounds)*1658350, (key,rounds,fn(rounds))
            mat[key] = (fn,(80,),1)
    if cfg.candidate:
        for key, source in [('auto',src), ('autoT',trans)]:
            ir = compile_spl(work, cfg.candidate, 'matrix_'+key, source)
            fn = build(work, 'matrix_'+key, matrix_ir(ir,0)).matrix
            fn.argtypes = [I32]
            fn.restype = I32
            assert fn(80) == 132668000
            mat[key] = (fn,(80,),1)
    x,y = [[I32(rng.getrandbits(32)).value for _ in range(N)] for _ in range(2)]
    edge = [-2**31,2**31-1,-98,-97,-96,-17,-16,-15,-1,0,1,15,16,17,96,97,98]
    x[:len(edge)] = edge
    a,b,c = [(I32*(N+1))(0,*arr) for arr in (x,y,[])]
    args = tuple(ct.byref(buf,4) for buf in (a,b,c))
    updates = bytes((I32*N)(*(i+j for i,j in zip(x,y))))
    guard = b'\x55'*ct.sizeof(c)
    groups = {}
    for op in OPS:
        vals = x
        if op == 'dot':
            vals = [i*j for i,j in zip(x,y)]
        if op.startswith('rem'):
            d = int(op[3:])
            vals = [v%d if v>=0 else -(-v%d) for v in x]
        for n in [-2**31,-1,*range(34),8191,N-1,N]:
            length = max(n,0)
            expected = I32(sum(vals[:length])).value if op != 'update' else 0
            for label, lib in libs.items():
                if not hasattr(lib,op):
                    continue
                fn = getattr(lib,op)
                fn.argtypes = [ct.c_void_p]*3+[I32]
                fn.restype = I32
                if op == 'update':
                    ct.memset(c,0x55,len(guard))
                got = fn(*args,n)
                assert got == expected, (op,n,label,got,expected)
                if op == 'update':
                    assert bytes(c) == guard[:4]+updates[:4*length]+guard[4+4*length:], (n,label)
                if n in (8191,N-1):
                    groups.setdefault(f'{op}-{n}',{})[label] = (fn,args+(n,), (64*N)//(n+1))
    groups['matrix'] = mat
    cpu = min(os.sched_getaffinity(0))
    os.sched_setaffinity(0,{cpu})
    print('Verified, CPU',cpu, flush=True)
    results = {}
    for name, cases in groups.items():
        print(name, end=' ', flush=True)
        results[name] = measure(cases,cfg.rounds,rng)
    (work/'samples-ms.json').write_text(json.dumps(results, indent=2))


if __name__ == '__main__':
    main()
