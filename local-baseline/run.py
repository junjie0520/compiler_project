#!/usr/bin/env python3
"""Verify and compare the frozen Project 5 compiler with an optional candidate."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import resource
import statistics
import subprocess
import tempfile
import time

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
ARTIFACTS = HERE / "artifacts"
CASES = HERE / "cases"
ANTLR = ARTIFACTS / "antlr-4.13.2-complete.jar"
RUNTIME = ARTIFACTS / "runtime.c"
EXAMPLES = ROOT / "examples"

FIXTURES = {
    "control": [(b"0\n", b"20\n"), (b"3\n", b"14\n"), (b"-2\n", b"20\n")],
    "effects": [
        (b"7\n", b"1\n1\n0\n1\n6\n7\n2\n1\n"),
        (b"-7\n", b"0\n1\n0\n1\n6\n-7\n-2\n-1\n"),
    ],
    "aggregates": [(b"4\n", b"17\n12\n22\n"), (b"-2\n", b"-1\n12\n4\n")],
}


def run(*command, stdin=None):
    try:
        return subprocess.run(
            command, input=stdin, capture_output=True, check=True, timeout=30
        ).stdout
    except subprocess.CalledProcessError as error:
        raise RuntimeError(
            f"{' '.join(map(str, command))} exited {error.returncode}\n"
            f"{error.stderr.decode(errors='replace')}"
        ) from error


def compile_spl(jar, source, executable, *, jvm_options=()):
    ir = executable.with_suffix(".ll")
    ir.write_bytes(run("java", "-Xmx128m", *jvm_options, "-cp", f"{jar}:{ANTLR}", "Main", "--emit-ir", source))
    run("opt-19", "-passes=verify", "-disable-output", ir)
    run("clang-19", "-O0", ir, RUNTIME, "-o", executable)
    return ir


def cpu_seconds():
    usage = resource.getrusage(resource.RUSAGE_CHILDREN)
    return usage.ru_utime + usage.ru_stime


def check(executable, data, expected):
    start_cpu = cpu_seconds()
    start_wall = time.perf_counter()
    actual = run(executable, stdin=data)
    timing = {
        "cpu_ms": (cpu_seconds() - start_cpu) * 1000,
        "wall_ms": (time.perf_counter() - start_wall) * 1000,
    }
    if actual != expected:
        raise RuntimeError(
            f"{executable.name}, stdin {data!r}: expected {expected!r}, got {actual!r}"
        )
    return timing


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=lambda path: Path(path).resolve())
    parser.add_argument("--rounds", type=int, default=10)
    parser.add_argument("--cpu", type=int, help="CPU to pin to, default is first allowed CPU")
    parser.add_argument("--json", type=Path, help="Write measured runs and summary")
    args = parser.parse_args()
    allowed = os.sched_getaffinity(0)
    cpu = min(allowed) if args.cpu is None else args.cpu
    if args.rounds < 1 or cpu not in allowed:
        parser.error("rounds must be positive and CPU must be in the process affinity mask")
    os.sched_setaffinity(0, {cpu})

    jars = {"original_spl": ARTIFACTS / "project.jar"}
    if args.candidate is not None:
        jars["candidate_spl"] = args.candidate
    for required in [*jars.values(), ANTLR, RUNTIME, ARTIFACTS / "revision.txt"]:
        if not required.is_file():
            parser.error(f"missing {required}")

    results = {
        "original_revision": (ARTIFACTS / "revision.txt").read_text().strip(),
        "jar_sha256": {name: hashlib.sha256(path.read_bytes()).hexdigest() for name, path in jars.items()},
        "java": subprocess.run(["java", "--version"], capture_output=True, text=True, check=True).stdout.splitlines()[0],
        "clang": run("clang-19", "--version").decode().splitlines()[0],
        "cpu": cpu,
        "rounds": args.rounds,
        "regression_inputs_per_jar": sum(map(len, FIXTURES.values())),
        "sample": {},
    }

    data = (EXAMPLES / "sample.stdin").read_bytes()
    expected = (EXAMPLES / "sample.stdout").read_bytes()
    with tempfile.TemporaryDirectory(prefix="project6-baseline-") as temp:
        work = Path(temp)
        for name, jar in jars.items():
            for case, inputs in FIXTURES.items():
                executable = work / f"{name}-{case}"
                compile_spl(jar, CASES / f"{case}.spl", executable)
                for case_data, case_expected in inputs:
                    check(executable, case_data, case_expected)
        print(f"[PASS] {len(FIXTURES)} regression programs, {results['regression_inputs_per_jar']} inputs per JAR")

        programs = {"c_o0": work / "c_o0"}
        run("clang-19", "-O0", CASES / "sample.c", RUNTIME, "-o", programs["c_o0"])
        for name, jar in jars.items():
            programs[name] = work / name
            ir_text = compile_spl(jar, EXAMPLES / "sample.spl", programs[name]).read_text()
            results["sample"][name] = {
                "ir_ops": {
                    op: len(re.findall(rf"^\s*(?:[%][\w.]+ = )?{op}\b", ir_text, re.M))
                    for op in ("alloca", "load", "store", "phi", "srem")
                }
            }

        samples = {name: [] for name in programs}
        order = list(programs.items())
        for round_no in range(args.rounds + 1):
            if len(order) == 2:
                run_order = order if round_no % 2 == 0 else order[::-1]
            else:
                offset = round_no % len(order)
                run_order = order[offset:] + order[:offset]
            for name, executable in run_order:
                timing = check(executable, data, expected)
                if round_no > 0:
                    samples[name].append(timing)

        print(f"[PASS] public sample, one warmup and {args.rounds} measured runs per version on CPU {cpu}")
        c_mean = statistics.mean(row["cpu_ms"] for row in samples["c_o0"])
        original_mean = statistics.mean(row["cpu_ms"] for row in samples["original_spl"])
        for name, rows in samples.items():
            mean = statistics.mean(row["cpu_ms"] for row in rows)
            median = statistics.median(row["cpu_ms"] for row in rows)
            results["sample"].setdefault(name, {}).update(
                runs=rows, cpu_mean_ms=mean, cpu_median_ms=median,
                speedup_vs_c=c_mean / mean, speedup_vs_original=original_mean / mean,
            )
            print(f"{name:14} CPU mean {mean:8.3f} ms  median {median:8.3f} ms  vs C {c_mean / mean:.3f}x")

    if args.json is not None:
        args.json.write_text(json.dumps(results, indent=2) + "\n")


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, subprocess.SubprocessError) as error:
        raise SystemExit(f"[FAIL] {error}") from error
