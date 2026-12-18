#!/usr/bin/env python3
"""Verify or regenerate the fixed expected outputs for the end-to-end workloads."""

import argparse
from collections import deque
from pathlib import Path

ROOT = Path(__file__).resolve().parent
MOD = 1_000_003


def random_values(seed):
    while True:
        seed = (seed * 75 + 74) % 65_521
        yield seed


def heapsort(n, seed):
    values = random_values(seed)
    ordered = sorted(next(values) % 8191 - 4095 for _ in range(n))
    checksum = 0
    for value in ordered:
        checksum = (checksum * 31 + value + 4095) % MOD
    return 1, ordered[n // 2] if n else 0, checksum


def graph_bfs(group_size, queries, seed):
    if not group_size:
        return 0, 0, 0
    graph = [
        [base + ((i + 1) % group_size),
         base + ((i * 3 + seed) % group_size),
         base + ((i * 5 + 7) % group_size),
         base + ((i * 11 + 17) % group_size)]
        for base in (0, group_size) for i in range(group_size)
    ]
    n = len(graph)
    total = longest = checksum = 0
    for q in range(queries):
        source = (q * 97 + seed) % n
        distance = {source: 0}
        pending = deque([source])
        while pending:
            u = pending.popleft()
            for v in graph[u]:
                if v not in distance:
                    distance[v] = distance[u] + 1
                    pending.append(v)
        total += len(distance)
        longest = max(longest, max(distance.values()))
        checksum += sum((i + 1) * (steps + 1) for i, steps in distance.items())
    return total, longest, checksum % MOD


def edit_distance(n, m, pairs, seed):
    values = random_values(seed)
    total = last = 0
    for _ in range(pairs):
        a = [next(values) % 23 for _ in range(n)]
        b = [next(values) % 23 for _ in range(m)]
        previous = list(range(m + 1))
        for i, x in enumerate(a, 1):
            row = [i]
            for j, y in enumerate(b, 1):
                row.append(min(previous[j] + 1, row[-1] + 1, previous[j - 1] + (x != y)))
            previous = row
        last = previous[-1]
        total += last
    return total, last


def pattern_search(n, m, queries, alphabet, seed):
    if m == 0 or m > n:
        return 0, 0
    values = random_values(seed)
    text = bytes(next(values) % alphabet for _ in range(n))
    count = checksum = 0
    for q in range(queries):
        start = (q * 997 + seed) % (n - m + 1)
        needle = text[start:start + m]
        match = text.find(needle)
        while match >= 0:
            count += 1
            checksum += match + q
            match = text.find(needle, match + 1)
    return count, checksum % MOD


def range_queries(n, operations, seed):
    if not n:
        return 0, 0, 0
    values = random_values(seed)
    data = [next(values) % 201 - 100 for _ in range(n)]
    fenwick = [0] * (n + 1)

    def add(pos, delta):
        i = pos + 1
        while i <= n:
            fenwick[i] += delta
            i += i & -i

    def first(count):
        total = 0
        while count:
            total += fenwick[count]
            count -= count & -count
        return total

    for pos, value in enumerate(data):
        add(pos, value)

    count = checksum = 0
    for _ in range(operations):
        pos = next(values) % n
        state = next(values)
        if state % 3 == 0:
            value = state % 201 - 100
            add(pos, value - data[pos])
            data[pos] = value
        else:
            left, right = sorted((pos, state % n))
            checksum += first(right + 1) - first(left)
            count += 1
    return count, sum(data), checksum % MOD


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true", help="Update the expected output files")
    args = parser.parse_args()
    workloads = (heapsort, graph_bfs, edit_distance, pattern_search, range_queries)
    checked = 0
    for solve in workloads:
        directory = ROOT / solve.__name__
        fixtures = [(directory / "input.txt", directory / "expected.txt")]
        fixtures += [(path, path.with_suffix(".out")) for path in sorted((directory / "checks").glob("*.in"))]
        for path, expected in fixtures:
            values = map(int, path.read_text().split())
            result = "".join(f"{value}\n" for value in solve(*values))
            if args.write:
                expected.write_text(result)
            elif expected.read_text() != result:
                raise SystemExit(f"output mismatch: {path}")
            checked += 1
    print(f"{checked} workload inputs {'generated' if args.write else 'verified'}")


if __name__ == "__main__":
    main()
