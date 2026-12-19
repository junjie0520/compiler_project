"""Compare a frozen compiler and a new build, including native .text and execution."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'local-baseline'))
import run
import simd_probe
import vectorize
import reductions


def compare(name, src, inputs, jars, work):
    artifacts = []
    for label, jar in jars.items():
        directory = work / label
        directory.mkdir(exist_ok=True)
        exe = directory / name
        ll = exe.with_suffix('.ll')
        ir = run.run('java', '-ea', '-Xmx128m', '-XX:ActiveProcessorCount=1',
                     '-cp', f'{jar}:{run.ANTLR}', 'Main', '--emit-ir', src)
        ll.write_bytes(ir)
        run.run('opt-19', '-passes=verify', '-disable-output', ll)
        run.run('clang-19', '-O0', ll, run.RUNTIME, '-o', exe)
        text = exe.with_suffix('.text')
        run.run('objcopy', '-j', '.text', '-O', 'binary', exe, text)
        for data, expected in inputs:
            run.check(exe, data, expected)
        artifacts.append((ir, text.read_bytes()))
    return name, len(inputs), artifacts[0][0] == artifacts[1][0], artifacts[0][1] == artifacts[1][1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path, help='New directory for generated IR and binaries')
    parser.add_argument('--baseline', type=Path, default=ROOT/'target/project-day4-v6.jar')
    parser.add_argument('--candidate', type=Path, default=ROOT/'target/project.jar')
    args = parser.parse_args()
    work = args.output.resolve()
    work.mkdir(parents=True)
    from compare_v5 import discover
    cases = discover(work)
    for name, source in [('simd', simd_probe.spl()), ('vector', vectorize.source()),
                         ('reductions', reductions.source_text())]:
        path = work / (name+'.spl')
        path.write_text(source)
        cases[name] = ('generated', path, [])
    jars = {'baseline':args.baseline, 'candidate':args.candidate}
    with ThreadPoolExecutor(4) as pool:
        jobs = [pool.submit(compare, k, src, inputs, jars, work) for k, (_,src,inputs) in cases.items()]
        results = [job.result() for job in jobs]
    for name, count, ir, text in results:
        print(f'{name:20} {count:2} inputs  IR={ir}  .text={text}')
    print(f'{len(results)} modules, {sum(r[1] for r in results)} inputs per compiler')
    if not all(ir and text for _,_,ir,text in results):
        raise SystemExit('Code generation changed')


if __name__ == '__main__':
    main()
