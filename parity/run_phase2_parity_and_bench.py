#!/usr/bin/env python3
"""Phase 2 A/B Differential Parity (50 seeds) & Benchmark Runner for DebianTerm Terminal Core."""

import argparse
import os
import statistics
import subprocess
import time
from pathlib import Path

JAVA_CP = "/root/debian-termux-rs/parity/java_classes_p2:/opt/android-sdk/android.jar"
KEYS = (
    "WCWIDTH",
    "KEYHANDLER",
    "TERM_STATE",
    "TERM_TEXT",
    "TERM_STYLES",
    "TERM_OUT",
    "TERM_SIXEL",
    "TERM_SEARCH",
)


def parse_lines(output: str) -> dict[str, str]:
    parsed: dict[str, str] = {}
    for line in output.strip().splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            parsed[k.strip()] = v.strip()
    return parsed


def run_parity(rust_bin: Path, seeds: int) -> None:
    passed = 0
    failures: list[str] = []
    max_err = 0

    for seed in range(1, seeds + 1):
        j_res = subprocess.run(
            ["java", "-cp", JAVA_CP, "LegacyTerminalHarness", "parity", "--seed", str(seed)],
            capture_output=True,
            text=True,
            check=True,
        )
        r_res = subprocess.run(
            [str(rust_bin), "parity-term", "--seed", str(seed)],
            capture_output=True,
            text=True,
            check=True,
        )
        jm = parse_lines(j_res.stdout)
        rm = parse_lines(r_res.stdout)

        seed_ok = True
        for key in KEYS:
            if jm.get(key) != rm.get(key):
                seed_ok = False
                max_err = 1
                failures.append(f"seed {seed} {key}:\n  java={jm.get(key)}\n  rust={rm.get(key)}")

        if seed_ok:
            passed += 1

    print(f"PARITY_RESULT={passed}/{seeds} MAX_ABS_ERROR={max_err}")
    if failures:
        for f in failures[:12]:
            print("DIFF:", f)
        raise SystemExit(1)


def run_bench(rust_bin: Path, iters: int) -> None:
    walls: list[float] = []
    rsss: list[float] = []
    for run in range(1, 4):
        t0 = time.perf_counter()
        proc = subprocess.Popen(
            [str(rust_bin), "bench-term", "--iters", str(iters)],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
        )
        _, status, ru = os.wait4(proc.pid, 0)
        stdout = proc.stdout.read().strip()
        stderr = proc.stderr.read().strip()
        if os.waitstatus_to_exitcode(status) != 0:
            raise RuntimeError(f"bench-term failed: {stderr}")
        wall_ms = (time.perf_counter() - t0) * 1000.0
        rss_mb = ru.ru_maxrss / 1024.0
        walls.append(wall_ms)
        rsss.append(rss_mb)
        print(f"RUN {run}: PROC_WALL_MS={wall_ms:.2f} PEAK_RSS_MB={rss_mb:.2f} | {stdout}")
    print(f"MEDIAN_WALL_MS={statistics.median(walls):.2f} MEDIAN_RSS_MB={statistics.median(rsss):.2f}")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--rust-bin", default="/root/debian-termux-rs/target/release/debianterm-cli")
    sub = parser.add_subparsers(dest="cmd", required=True)
    sp = sub.add_parser("parity")
    sp.add_argument("--seeds", type=int, default=50)
    sb = sub.add_parser("bench")
    sb.add_argument("--iters", type=int, default=10)
    args = parser.parse_args()

    rust_bin = Path(args.rust_bin)
    if args.cmd == "parity":
        run_parity(rust_bin, args.seeds)
    else:
        run_bench(rust_bin, args.iters)


if __name__ == "__main__":
    main()
