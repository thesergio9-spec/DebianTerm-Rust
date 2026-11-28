#!/usr/bin/env python3
"""A/B Differential Parity (50 seeds) & 4-Stage Benchmark Runner for DebianTerm Core."""

import argparse
import os
import resource
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

JAVA_CP = "/root/debian-termux-rs/parity/java_classes:/root/debian-termux/libs/xz-1.9.jar:/opt/android-sdk/android.jar"
FIXTURE_XZ = Path("/root/debian-termux-rs/parity/fixtures/bench_fixture.tar.xz")


def parse_lines(output: str) -> dict[str, str]:
    parsed = {}
    for line in output.strip().splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            parsed[k.strip()] = v.strip()
    return parsed


def max_pixel_abs_error(java_path: Path, rust_path: Path) -> tuple[int, int]:
    jb = java_path.read_bytes()
    rb = rust_path.read_bytes()
    if len(jb) != len(rb):
        return (255, abs(len(jb) - len(rb)))
    max_err = 0
    diff_count = 0
    for a, b in zip(jb, rb):
        d = abs(a - b)
        if d > max_err:
            max_err = d
        if d != 0:
            diff_count += 1
    return (max_err, diff_count)


def run_parity(rust_bin: Path, seeds: int) -> None:
    passed = 0
    max_err_overall = 0
    failures = []
    with tempfile.TemporaryDirectory(prefix="dt-ab-parity-") as tmp:
        root = Path(tmp)
        for seed in range(1, seeds + 1):
            wdir = root / f"seed_{seed}"
            wdir.mkdir(parents=True, exist_ok=True)
            j_res = subprocess.run(
                ["java", "-cp", JAVA_CP, "LegacyBaselineHarness", "parity", "--seed", str(seed), "--workdir", str(wdir)],
                capture_output=True, text=True, check=True,
            )
            r_res = subprocess.run(
                [str(rust_bin), "parity", "--seed", str(seed), "--workdir", str(wdir)],
                capture_output=True, text=True, check=True,
            )
            jm = parse_lines(j_res.stdout)
            rm = parse_lines(r_res.stdout)

            ok = True
            for key in ("SIXEL", "TAR", "RFB"):
                if jm.get(key) != rm.get(key):
                    ok = False
                    failures.append(f"seed {seed} {key}: java={jm.get(key)} rust={rm.get(key)}")

            s_err, _ = max_pixel_abs_error(wdir / "sixel_java.bin", wdir / "sixel_rust.bin")
            r_err, _ = max_pixel_abs_error(wdir / "rfb_java.bin", wdir / "rfb_rust.bin")
            max_err_overall = max(max_err_overall, s_err, r_err)
            if ok and s_err == 0 and r_err == 0:
                passed += 1

    print(f"PARITY_RESULT={passed}/{seeds} MAX_ABS_ERROR={max_err_overall}")
    if failures:
        for f in failures[:10]:
            print("FAIL:", f)
        raise SystemExit(1)


def run_rust_bench(rust_bin: Path, iters: int) -> None:
    with tempfile.TemporaryDirectory(prefix="dt-rust-bench-") as tmp:
        wdir = Path(tmp)
        shutil.copy2(FIXTURE_XZ, wdir / "bench_fixture.tar.xz")
        t0 = time.perf_counter()
        proc = subprocess.Popen(
            [str(rust_bin), "bench", "--iters", str(iters), "--workdir", str(wdir)],
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
        )
        _, status, ru = os.wait4(proc.pid, 0)
        stdout = proc.stdout.read()
        stderr = proc.stderr.read()
        if os.waitstatus_to_exitcode(status) != 0:
            raise RuntimeError(f"bench failed: {stderr}")
        proc_ms = (time.perf_counter() - t0) * 1000.0
        rss_mb = ru.ru_maxrss / 1024.0
        print(stdout.strip())
        print(f"PROC_WALL_MS={proc_ms:.2f} PEAK_RSS_MB={rss_mb:.2f}")


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument("--rust-bin", default="/root/debian-termux-rs/target/release/debianterm-cli")
    sub = p.add_subparsers(dest="cmd", required=True)
    sp = sub.add_parser("parity")
    sp.add_argument("--seeds", type=int, default=50)
    sb = sub.add_parser("bench")
    sb.add_argument("--iters", type=int, default=5)
    args = p.parse_args()

    rust_bin = Path(args.rust_bin)
    if args.cmd == "parity":
        run_parity(rust_bin, args.seeds)
    else:
        run_rust_bench(rust_bin, args.iters)


if __name__ == "__main__":
    main()
