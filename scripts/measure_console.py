#!/usr/bin/env python3
"""Measures console-api latency through the nginx proxy (browser path) on the local Compose stack.

Sequential warm requests per endpoint (after warm-up), wall-clock from this client. Reports nearest-rank p50/p95
and max plus response size. Single machine, no concurrency: this characterises dashboard responsiveness on the
demo dataset, it is not a load or capacity benchmark.

    python3 scripts/measure_console.py --runs 30 --out artifacts/dashboard/api-latency.json
"""
import argparse
import json
import math
import platform
import time
import urllib.request


def get(url: str) -> tuple[float, int, bytes]:
    t0 = time.perf_counter()
    with urllib.request.urlopen(url, timeout=30) as r:
        body = r.read()
        status = r.status
    return (time.perf_counter() - t0) * 1000, status, body


def pct(values: list[float], p: float) -> float:
    s = sorted(values)
    return s[max(0, math.ceil(p / 100 * len(s)) - 1)]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://127.0.0.1:3000")
    ap.add_argument("--runs", type=int, default=30)
    ap.add_argument("--warmup", type=int, default=3)
    ap.add_argument("--pause", type=float, default=0.1,
                    help="seconds between requests; nginx limits /api/v1 to 20 r/s (burst 40) per client")
    ap.add_argument("--out")
    args = ap.parse_args()

    now = int(time.time() * 1000)
    rng = f"start={now - 15 * 60_000}&end={now}"
    _, _, body = get(f"{args.base}/api/v1/traces?{rng}&limit=1")
    traces = json.loads(body)["traces"]
    endpoints = {
        "status": "/api/v1/status",
        "services": "/api/v1/services",
        "traces (15 min, limit 50)": f"/api/v1/traces?{rng}&limit=50",
        "topology (15 min)": f"/api/v1/topology?{rng}",
        "metrics (15 min, 5 PromQL range queries)": f"/api/v1/metrics?{rng}",
    }
    if traces:
        endpoints["trace detail"] = f"/api/v1/traces/{traces[0]['traceId']}"

    results = {}
    for name, path in endpoints.items():
        url = args.base + path
        for _ in range(args.warmup):
            get(url)
            time.sleep(args.pause)
        samples, size = [], 0
        for _ in range(args.runs):
            ms, status, body = get(url)
            assert status == 200, (name, status)
            samples.append(ms)
            size = len(body)
            time.sleep(args.pause)
        results[name] = {
            "p50_ms": round(pct(samples, 50), 1),
            "p95_ms": round(pct(samples, 95), 1),
            "max_ms": round(max(samples), 1),
            "runs": args.runs,
            "response_bytes": size,
        }
        print(f"{name:45s} p50 {results[name]['p50_ms']:7.1f} ms  p95 {results[name]['p95_ms']:7.1f} ms  "
              f"max {results[name]['max_ms']:7.1f} ms  {size:8d} B")
    if args.out:
        meta = {"measured_at_ms": now, "base": args.base, "warmup": args.warmup, "pause_s": args.pause, "host": platform.platform(),
                "cpus": __import__("os").cpu_count(), "method": __doc__.strip().splitlines()[0]}
        with open(args.out, "w") as f:
            json.dump({"meta": meta, "endpoints": results}, f, indent=2)
            f.write("\n")


if __name__ == "__main__":
    main()
