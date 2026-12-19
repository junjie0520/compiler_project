#!/usr/bin/env python3
"""Verify or regenerate the fixed expected outputs for the end-to-end workloads.

The suite is organised by application direction and by the language features it
covers, not by individual optimisation passes.  Each case has an independent
Python model here so that expected outputs do not come from the compilers under
test.  The models mirror the SPL programs' observable behaviour, including
C-style signed division and remainder.
"""

import argparse
from bisect import bisect_left, bisect_right
from math import gcd
from pathlib import Path

ROOT = Path(__file__).resolve().parent
MOD = 1_000_003


def trunc_div(a, b):
    quotient = abs(a) // abs(b)
    return -quotient if (a < 0) != (b < 0) else quotient


def trunc_rem(a, b):
    return a - trunc_div(a, b) * b


def sort_search(n, queries, state):
    n = max(0, min(n, 16384))
    values = []
    for _ in range(n):
        state = (state * 75 + 74) % 65_521
        values.append(state % 2001 - 1000)
    values.sort()
    sorted_flag = all(values[i - 1] <= values[i] for i in range(1, n))
    total = sum(values)
    mean = trunc_div(total, n) if n else 0
    checksum = 0
    for value in values:
        checksum = trunc_rem(checksum * 31 + value, MOD)
    found = 0
    for _ in range(max(0, queries)):
        state = (state * 75 + 74) % 65_521
        target = state % 2001 - 1000
        if n and (target < values[0] or target > values[-1]):
            continue
        found += bisect_right(values, target) - bisect_left(values, target)
    middle = values[n // 2] if n else 0
    return middle, 0 if sorted_flag else 1, mean, checksum, found


def graph_routes(n, sources, state):
    if n < 1:
        return 0, 0
    n = min(n, 64)
    weights = [[0] * n for _ in range(n)]
    for i in range(n):
        for j in range(n):
            if i == j:
                weights[i][j] = 0
                continue
            state = (state * 75 + 74) % 65_521
            weights[i][j] = 1_000_000 if state % 5 == 0 else state % 900 + 1

    total = checksum = 0
    for s in range(max(0, sources)):
        distance = [1_000_000] * n
        used = [False] * n
        source = (s * 97 + state) % n
        distance[source] = 0
        i = 0
        while i < n:
            u = -1
            best = 1_000_000
            for j in range(n):
                if not used[j] and distance[j] < best:
                    best = distance[j]
                    u = j
            if u < 0:
                i = n
            else:
                used[u] = True
                for v in range(n):
                    if not used[v] and weights[u][v] < 1_000_000:
                        candidate = distance[u] + weights[u][v]
                        if candidate < distance[v]:
                            distance[v] = candidate
                i += 1
        total += sum(distance)
        for i in range(n):
            checksum = (checksum + (distance[i] % 1000) * (i + 1)) % MOD
    return total, checksum


def knapsack_dp(n, capacity, state):
    if n < 1:
        return 0, 0
    n = min(n, 256)
    capacity = max(0, min(capacity, 2048))
    weights = []
    values = []
    for _ in range(n):
        state = (state * 75 + 74) % 65_521
        weights.append(state % 32 + 1)
        state = (state * 75 + 74) % 65_521
        values.append(state % 100 + 1)
    dp = [0] * (capacity + 1)
    for i in range(n):
        for c in range(capacity, weights[i] - 1, -1):
            candidate = dp[c - weights[i]] + values[i]
            if candidate > dp[c]:
                dp[c] = candidate
    checksum = 0
    for value in dp:
        checksum = (checksum * 31 + value) % MOD
    return dp[capacity], checksum


def count_queens(board):
    if board == 0:
        return 1
    columns = [False] * board
    diagonal1 = [False] * (2 * board + 1)
    diagonal2 = [False] * (2 * board + 1)

    def search(row):
        if row == board:
            return 1
        solutions = 0
        for column in range(board):
            if columns[column] or diagonal1[row + column] or diagonal2[row - column + board]:
                continue
            columns[column] = diagonal1[row + column] = diagonal2[row - column + board] = True
            solutions += search(row + 1)
            columns[column] = diagonal1[row + column] = diagonal2[row - column + board] = False
        return solutions

    return search(0)


def queens(boards, *sizes):
    output = []
    total = checksum = 0
    for b in range(max(0, boards)):
        board = sizes[b] if b < len(sizes) else 0
        board = max(0, min(board, 12))
        solutions = count_queens(board)
        output.append(solutions)
        total += solutions
        checksum = (checksum * 131 + solutions + board * 17) % MOD
    output.append(total)
    output.append(checksum)
    return tuple(output)


def text_hash(n, m, queries, state):
    n = max(0, min(n, 32768))
    if m < 1 or m > n:
        return 0, 0
    seed = state
    text = []
    for _ in range(n):
        state = (state * 75 + 74) % 65_521
        text.append(state % 26 + 1)
    prefix = [0] * (n + 1)
    power = [0] * (n + 1)
    power[0] = 1
    for i in range(n):
        power[i + 1] = (power[i] * 31) % 40961
        prefix[i + 1] = (prefix[i] * 31 + text[i]) % 40961

    total = checksum = 0
    for q in range(max(0, queries)):
        start = (q * 997 + seed) % (n - m + 1)
        pattern_hash = (prefix[start + m] - prefix[start] * power[m] % 40961 + 40961) % 40961
        needle = text[start:start + m]
        for pos in range(n - m + 1):
            other = (prefix[pos + m] - prefix[pos] * power[m] % 40961 + 40961) % 40961
            if other == pattern_hash and text[pos:pos + m] == needle:
                total += 1
                checksum = (checksum + pos + q) % MOD
    return total, checksum


def numbers(limit, queries, pairs, state):
    if limit < 2:
        return 0, 0, 0, 0, 0, 0, 0, 0
    limit = min(limit, 100_000)
    composite = [False] * (limit + 1)
    prefix = [0] * (limit + 1)
    count = total = 0
    for i in range(2, limit + 1):
        if not composite[i]:
            count += 1
            total += i
            if i * i <= limit:
                for j in range(i * i, limit + 1, i):
                    composite[j] = True
        prefix[i] = count

    checksum = 0
    for q in range(max(0, queries)):
        state = (state * 75 + 74) % 65_521
        left = 2 + state % (limit - 1)
        state = (state * 75 + 74) % 65_521
        right = 2 + state % (limit - 1)
        if left > right:
            left, right = right, left
        checksum = (checksum + (prefix[right] - prefix[left - 1]) * (q + 1)) % MOD

    gcd_sum = lcm_checksum = pair_total = 0
    for _ in range(max(0, pairs)):
        state = (state * 75 + 74) % 65_521
        a = state % 2001 - 1000
        state = (state * 75 + 74) % 65_521
        b = state % 2001 - 1000
        g = gcd(a, b)
        gcd_sum += g
        common = abs(trunc_div(a, g) * b) if g else 0
        lcm_checksum = (lcm_checksum + common) % MOD
        pair_total += a

    power_sum = 0
    for i in range(8):
        state = (state * 75 + 74) % 65_521
        x = state % 13 + 1
        exponent = i % 5 + 1
        power_sum = (power_sum + x ** exponent) % MOD

    if pairs > 0:
        mean = trunc_div(pair_total, pairs)
        remainder = trunc_rem(pair_total, 1000)
    else:
        mean = 0
        remainder = 0
    return count, total, checksum, gcd_sum, lcm_checksum, power_sum, mean, remainder


def records(n, state):
    n = max(0, min(n, 64))
    entries = []
    for _ in range(n):
        state = (state * 75 + 74) % 65_521
        price = state % 200 + 1
        state = (state * 75 + 74) % 65_521
        quantity = state % 20 + 1
        state = (state * 75 + 74) % 65_521
        notes0 = state % 100
        state = (state * 75 + 74) % 65_521
        notes1 = state % 100
        entries.append((price, quantity, [notes0, notes1, price + quantity]))

    total = sum(price * quantity for price, quantity, _ in entries)
    score_sum = 0
    for price, quantity, notes in entries:
        score_sum = (score_sum + (price + 1) * quantity + notes[0]) % MOD

    audit_count = 0
    checksum = 0
    for i, (price, quantity, notes) in enumerate(entries):
        if price > 100:
            audit_count += 1
            checksum = (checksum + notes[i % 3]) % MOD
        if quantity > 18:
            checksum = (checksum + price) % MOD
        else:
            audit_count += 1
            checksum = (checksum + price) % MOD

    if n > 0:
        scale = trunc_div(total, n)
        scaled = scale * 2 + trunc_rem(scale, 7)
    else:
        scale = 0
        scaled = 0
    saved_price = total
    saved_quantity = n
    saved_notes0 = scale
    saved_notes1 = audit_count
    saved_notes2 = trunc_rem(saved_price, 1000)
    return (5, total, score_sum, scaled, scale, checksum, audit_count,
            saved_price, saved_quantity, saved_notes0, saved_notes1, saved_notes2)


def filters(n, state):
    n = max(0, min(n, 32768))
    signal = []
    for _ in range(n):
        state = (state * 75 + 74) % 65_521
        signal.append(state % 2001 - 1000)

    def smooth(source, dest):
        for i in range(n):
            left = source[i]
            center = source[i]
            right = source[i]
            if i > 0:
                left = source[i - 1]
            if i + 1 < n:
                right = source[i + 1]
            dest[i] = trunc_div(left + center * 2 + right, 4)

    filtered = [0] * n
    smooth(signal, filtered)
    smooth(filtered, filtered)

    total = 0
    for i in range(n):
        filtered[i] = filtered[i] + filtered[i]
        total += filtered[i]
    for i in range(n):
        filtered[i] = filtered[i] + signal[i]
        total += filtered[i]

    checksum = 0
    for value in filtered:
        checksum = trunc_rem(checksum * 31 + value, MOD)
    middle = filtered[n // 2] if n else 0
    return middle, total, checksum


WORKLOADS = {
    "sort_search": sort_search,
    "graph_routes": graph_routes,
    "knapsack_dp": knapsack_dp,
    "queens": queens,
    "text_hash": text_hash,
    "numbers": numbers,
    "records": records,
    "filters": filters,
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--write", action="store_true", help="Update the expected output files")
    args = parser.parse_args()
    checked = 0
    for name, solve in WORKLOADS.items():
        directory = ROOT / name
        fixtures = [(directory / "input.txt", directory / "expected.txt")]
        fixtures += [(path, path.with_suffix(".out")) for path in sorted((directory / "checks").glob("*.in"))]
        for path, expected in fixtures:
            values = list(map(int, path.read_text().split()))
            result = solve(*values)
            if isinstance(result, int):
                result = (result,)
            text = "".join(f"{value}\n" for value in result)
            if args.write:
                expected.write_text(text)
            elif expected.read_text() != text:
                raise SystemExit(f"output mismatch: {path}")
            checked += 1
    print(f"{checked} workload inputs {'generated' if args.write else 'verified'}")


if __name__ == "__main__":
    main()
