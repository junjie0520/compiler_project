#!/usr/bin/env python3
"""Check and time local SPL benchmarks against frozen SPL and equivalent C baselines."""

import argparse
import hashlib
import json
import os
from dataclasses import dataclass
from pathlib import Path
import statistics
import subprocess
import tempfile

from run import ANTLR, ARTIFACTS, CASES, EXAMPLES, HERE, ROOT, RUNTIME, check, compile_spl, run


@dataclass(frozen=True)
class Case:
    id: str
    owner: str
    source: Path
    reference: Path
    input: Path
    expected: Path
    checks: tuple[tuple[Path, Path], ...] = ()


def discover_cases(suite):
    cases = []
    groups = ()
    if suite != "workloads":
        cases.append(Case("sample", "public", EXAMPLES / "sample.spl", CASES / "sample.c",
                          EXAMPLES / "sample.stdin", EXAMPLES / "sample.stdout"))
        groups = ("a", "b", "c")
    if suite != "diagnostics":
        groups += ("workloads",)
    seen = {case.id for case in cases}
    for owner in groups:
        group = HERE / "bench" / owner
        for directory in sorted(group.iterdir()) if group.is_dir() else ():
            if not directory.is_dir() or directory.name.startswith("."):
                continue
            case_id = directory.name
            if case_id in seen:
                raise ValueError(f"duplicate benchmark id: {case_id} ({directory})")
            seen.add(case_id)
            files = tuple(directory / name for name in ("program.spl", "reference.c", "input.txt", "expected.txt"))
            for path in files:
                if not path.is_file():
                    raise ValueError(f"missing benchmark file: {path}")
            check_dir = directory / "checks"
            inputs = sorted(check_dir.glob("*.in"))
            outputs = sorted(check_dir.glob("*.out"))
            if {path.stem for path in inputs} != {path.stem for path in outputs}:
                raise ValueError(f"every .in must have a matching .out in {check_dir}")
            cases.append(Case(case_id, owner, *files, tuple((path, path.with_suffix(".out")) for path in inputs)))
    if not cases:
        raise ValueError(f"no benchmarks found for suite: {suite}")
    return cases


def benchmark(case, original, candidate, candidate_options, rounds):
    row = {
        "id": case.id, "owner": case.owner, "correct": False,
        "c_ms": None, "original_ms": None, "candidate_ms": None,
        "speedup": None, "speedup_vs_original": None, "runs": {},
        "correctness_inputs": len(case.checks) + 1,
    }
    try:
        with tempfile.TemporaryDirectory(prefix="project6-bench-") as temp:
            work = Path(temp)
            executables = {name: work / name for name in ("c", "original", "candidate")}
            run("clang-19", "-O0", case.reference, RUNTIME, "-o", executables["c"])
            jvm_options = ("-XX:-UsePerfData",)
            compile_spl(original, case.source, executables["original"], jvm_options=jvm_options)
            compile_spl(candidate, case.source, executables["candidate"],
                        jvm_options=(*jvm_options, *candidate_options))

            # Small inputs and the performance input must all match before timing.
            timing_data, timing_expected = case.input.read_bytes(), case.expected.read_bytes()
            for data_path, expected_path in (*case.checks, (case.input, case.expected)):
                if data_path == case.input:
                    data, expected = timing_data, timing_expected
                else:
                    data, expected = data_path.read_bytes(), expected_path.read_bytes()
                for executable in executables.values():
                    try:
                        check(executable, data, expected)
                    except (OSError, RuntimeError, subprocess.SubprocessError) as error:
                        raise RuntimeError(f"{data_path.name}, {executable.name}: {error}") from error

            # The last correctness run warmed each executable on the timing input.
            samples = {name: [] for name in executables}
            for round_no in range(rounds):
                pair = ("c", "candidate") if round_no % 2 == 0 else ("candidate", "c")
                for name in (*pair, "original"):
                    samples[name].append(check(executables[name], timing_data, timing_expected))
        means = {name: statistics.mean(run_stats["cpu_ms"] for run_stats in group) for name, group in samples.items()}
        row.update(
            correct=True, runs=samples, c_ms=means["c"], original_ms=means["original"],
            candidate_ms=means["candidate"],
            speedup=means["c"] / means["candidate"] if means["candidate"] else None,
            speedup_vs_original=means["original"] / means["candidate"] if means["candidate"] else None,
        )
    except (OSError, RuntimeError, subprocess.SubprocessError) as error:
        row["error"] = str(error)
    return row


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--candidate", type=lambda path: Path(path).resolve(), default=ROOT / "target/project.jar")
    parser.add_argument("--candidate-revision", help="Revision used to build the candidate JAR, if known")
    parser.add_argument("--opt", help="Candidate JVM spl.opt override, such as none, cfg, loop or cfg,loop")
    parser.add_argument("--suite", choices=("diagnostics", "workloads", "all"), default="diagnostics",
                        help="Select the benchmark suite (default: diagnostics)")
    parser.add_argument("--case", action="append", help="Run only this case id. May be repeated")
    parser.add_argument("--list", action="store_true", help="List discovered benchmarks and exit")
    parser.add_argument("--rounds", type=int, default=10)
    parser.add_argument("--cpu", type=int, help="Logical CPU to use, default is the first allowed CPU")
    parser.add_argument("--json", type=Path, help="Write metadata, results and individual timings")
    args = parser.parse_args()

    try:
        cases = discover_cases(args.suite)
    except ValueError as error:
        parser.error(str(error))
    if args.case:
        unknown = set(args.case) - {case.id for case in cases}
        if unknown:
            parser.error(f"unknown case id: {', '.join(sorted(unknown))}")
        cases = [case for case in cases if case.id in args.case]
    if args.list:
        for case in cases:
            print(f"{case.id:<18} {case.owner:<8} {len(case.checks) + 1} inputs")
        return 0

    allowed_cpus = os.sched_getaffinity(0)
    cpu = min(allowed_cpus) if args.cpu is None else args.cpu
    if args.rounds < 1 or cpu not in allowed_cpus:
        parser.error("rounds must be positive and CPU must be allowed")

    original = ARTIFACTS / "project.jar"
    revision = ARTIFACTS / "revision.txt"
    for file in (original, revision, ANTLR, RUNTIME):
        if not file.is_file():
            parser.error(f"missing M0 artifact {file}. See local-baseline/README.md to rebuild the snapshot.")
    if not args.candidate.is_file():
        parser.error(f"candidate not found: {args.candidate}. Run make build or pass --candidate.")

    os.sched_setaffinity(0, {cpu})
    options = () if args.opt is None else (f"-Dspl.opt={args.opt}",)
    report = {
        "suite": args.suite,
        "workspace_head": run("git", "-C", ROOT, "rev-parse", "HEAD").decode().strip(),
        "workspace_source_dirty": bool(run("git", "-C", ROOT, "status", "--porcelain", "--", "src")),
        "original_revision": revision.read_text().strip(),
        "candidate_revision": args.candidate_revision,
        "candidate_jar": str(args.candidate),
        "jar_sha256": {"original": sha256(original), "candidate": sha256(args.candidate)},
        "candidate_opt": args.opt,
        "java": run("java", "-XX:-UsePerfData", "--version").decode().splitlines()[0],
        "clang": run("clang-19", "--version").decode().splitlines()[0],
        "opt": run("opt-19", "--version").decode().strip(),
        "cpu": cpu,
        "rounds": args.rounds,
        "cases": [],
    }
    print(f"CPU {cpu} | {args.rounds} measured rounds | candidate opt: {args.opt if args.opt is not None else 'JAR default'}")
    print(f"{'case':<18} {'C ms':>10} {'original':>10} {'candidate':>10} {'vs C':>8} {'vs original':>12}")
    for case in cases:
        row = benchmark(case, original, args.candidate, options, args.rounds)
        report["cases"].append(row)
        if row["correct"]:
            vs_c = f'{row["speedup"]:.3f}x' if row["speedup"] is not None else "n/a"
            vs_original = f'{row["speedup_vs_original"]:.3f}x' if row["speedup_vs_original"] is not None else "n/a"
            print(f'{case.id:<18} {row["c_ms"]:>10.3f} {row["original_ms"]:>10.3f} '
                  f'{row["candidate_ms"]:>10.3f} {vs_c:>8} {vs_original:>12}', flush=True)
        else:
            print(f'[FAIL] {case.id}: {row["error"]}', flush=True)

    if args.json is not None:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(report, indent=2) + "\n")
        print(f"JSON report: {args.json}")
    passed = sum(row["correct"] for row in report["cases"])
    print(f"{passed}/{len(cases)} programs matched their expected output in every version.")
    return int(passed != len(cases))


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, RuntimeError, subprocess.SubprocessError) as error:
        raise SystemExit(f"[FAIL] {error}") from error
