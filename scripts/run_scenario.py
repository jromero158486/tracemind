#!/usr/bin/env python3
"""Runs one debugging-lab failure scenario end to end and measures it from the client side.

Phases: baseline (scenario off) -> fault (scenario switched on through the gateway) -> fixed (scenario off again).
Each phase drives the same closed-loop workload (fixed concurrency, short fixed think time) against the endpoint the scenario
affects and records every request's latency, status and trace ID. Prometheus is then asked for the server-side view of
the same windows. Output: a JSON file with raw per-phase statistics plus example trace IDs for each phase.

This is a local, single-machine demonstration, not a capacity benchmark. Stdlib only.
"""
import argparse
import json
import random
import statistics
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone

SCENARIOS = {
    # scenario: (method, path, body, default concurrency)
    "slow-query": ("GET", "/api/products/{sku}", None, 4),
    "n-plus-one": ("GET", "/api/products?limit=100", None, 4),
    "timeout": ("POST", "/api/checkout", "order", 4),
    "exception": ("POST", "/api/checkout", "order", 4),
    "pool-exhaustion": ("POST", "/api/checkout", "order", 16),
}
SKUS = ["LAMP-001", "MUG-002", "BOOK-003", "CABLE-004", "CHAIR-005"]


def request(base, method, path, body, timeout=10.0, request_id=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(base + path, data=data, method=method)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if request_id:
        req.add_header("X-Request-Id", request_id)
    start = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            resp.read()
            status, headers = resp.status, resp.headers
    except urllib.error.HTTPError as err:
        err.read()
        status, headers = err.code, err.headers
    except (urllib.error.URLError, TimeoutError):
        status, headers = 0, {}
    return status, (time.perf_counter() - start) * 1000.0, headers.get("X-Trace-Id") if headers else None


def percentile(values, q):
    if not values:
        return None
    ordered = sorted(values)
    rank = max(1, round(q / 100.0 * len(ordered) + 0.5 - 1e-9))  # nearest-rank
    return round(ordered[min(rank, len(ordered)) - 1], 2)


def run_phase(args, name, scenario, seconds, concurrency, rng_seed):
    method, template, body_kind, _ = SCENARIOS[scenario]
    results, lock = [], threading.Lock()
    deadline = time.monotonic() + seconds
    started = datetime.now(timezone.utc)

    def worker(index):
        rng = random.Random(rng_seed * 1000 + index)
        n = 0
        while time.monotonic() < deadline:
            sku = rng.choice(SKUS)
            body = {"sku": sku, "quantity": 1} if body_kind == "order" else None
            rid = f"lab-{scenario}-{name}-{index}-{n}"
            status, ms, trace = request(args.gateway, method, template.format(sku=sku), body, request_id=rid)
            with lock:
                results.append({"status": status, "ms": ms, "trace_id": trace, "sku": sku})
            n += 1
            time.sleep(args.think_ms / 1000.0)

    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        list(pool.map(worker, range(concurrency)))
    ended = datetime.now(timezone.utc)
    latencies = [r["ms"] for r in results]
    ok = [r for r in results if 200 <= r["status"] < 300]
    errors = [r for r in results if not (200 <= r["status"] < 300)]
    by_status = {}
    for r in results:
        by_status[str(r["status"])] = by_status.get(str(r["status"]), 0) + 1
    return {
        "phase": name,
        "started_at": started.isoformat(),
        "ended_at": ended.isoformat(),
        "requests": len(results),
        "throughput_rps": round(len(results) / max((ended - started).total_seconds(), 1e-9), 2),
        "error_rate": round(len(errors) / len(results), 4) if results else None,
        "status_counts": by_status,
        "latency_ms": {
            "p50": percentile(latencies, 50), "p95": percentile(latencies, 95), "p99": percentile(latencies, 99),
            "mean": round(statistics.fmean(latencies), 2) if latencies else None,
            "max": round(max(latencies), 2) if latencies else None,
        },
        "example_traces": {
            "ok": [r["trace_id"] for r in ok if r["trace_id"]][:3],
            "error": [r["trace_id"] for r in errors if r["trace_id"]][:3],
        },
    }


def prometheus_view(prom, scenario, start, end):
    """Server-side p95 per service and fault-gauge maximum over one phase window (instant queries at its end)."""
    window = max(int((end - start).total_seconds()), 10)
    queries = {
        "server_p95_ms_by_service": (
            "histogram_quantile(0.95, sum by (service_name, le) (increase("
            "tracemind_traces_span_metrics_duration_milliseconds_bucket{span_kind=\"SPAN_KIND_SERVER\"}"
            f"[{window}s])))"),
        "fault_active_max": f"max(max_over_time(tracemind_fault_active{{scenario=\"{scenario}\"}}[{window}s]))",
    }
    view = {}
    for key, promql in queries.items():
        url = prom + "/api/v1/query?" + urllib.parse.urlencode({"query": promql, "time": end.timestamp()})
        try:
            with urllib.request.urlopen(url, timeout=10) as resp:
                data = json.load(resp)["data"]["result"]
        except (urllib.error.URLError, KeyError, ValueError):
            view[key] = None
            continue
        if key == "fault_active_max":
            view[key] = float(data[0]["value"][1]) if data else None
        else:
            view[key] = {d["metric"].get("service_name", "?"): round(float(d["value"][1]), 2)
                         for d in data if d["value"][1] not in ("NaN", "+Inf")}
    return view


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("scenario", choices=sorted(SCENARIOS))
    parser.add_argument("--gateway", default="http://127.0.0.1:8080")
    parser.add_argument("--prometheus", default="http://127.0.0.1:9090")
    parser.add_argument("--phase-seconds", type=int, default=30)
    parser.add_argument("--concurrency", type=int)
    parser.add_argument("--think-ms", type=int, default=20,
                        help="pause after each request per worker; keeps trace volume within Jaeger's in-memory store")
    parser.add_argument("--settle-seconds", type=int, default=12,
                        help="pause between phases so rate windows and the 5 s scrape do not blend phases")
    parser.add_argument("--seed", type=int, default=7)
    parser.add_argument("--out", help="write the JSON report here")
    args = parser.parse_args()

    scenario = args.scenario
    concurrency = args.concurrency or SCENARIOS[scenario][3]
    status, _, _ = request(args.gateway, "DELETE", "/api/lab/scenarios", None)
    if status != 204:
        sys.exit(f"Lab API not available (DELETE /api/lab/scenarios -> {status}); is TRACEMIND_FAULTS_ENABLED on?")

    phases = []
    for index, name in enumerate(["baseline", "fault", "fixed"]):
        if name == "fault":
            duration = args.phase_seconds + 30
            status, _, _ = request(args.gateway, "POST", f"/api/lab/scenarios/{scenario}",
                                   {"durationSeconds": duration})
            if status != 200:
                sys.exit(f"Could not activate {scenario}: HTTP {status}")
        elif name == "fixed":
            request(args.gateway, "DELETE", f"/api/lab/scenarios/{scenario}", None)
        print(f"[{scenario}] {name}: {args.phase_seconds}s at concurrency {concurrency}", file=sys.stderr)
        phase = run_phase(args, name, scenario, args.phase_seconds, concurrency, args.seed + index)
        phases.append(phase)
        if name == "fault":
            request(args.gateway, "DELETE", f"/api/lab/scenarios/{scenario}", None)
        time.sleep(args.settle_seconds)

    for phase in phases:
        phase["prometheus"] = prometheus_view(args.prometheus, scenario,
                                              datetime.fromisoformat(phase["started_at"]),
                                              datetime.fromisoformat(phase["ended_at"]))
    method, path, _, _ = SCENARIOS[scenario]
    report = {
        "scenario": scenario,
        "workload": {"method": method, "path": path, "concurrency": concurrency,
                     "phase_seconds": args.phase_seconds, "think_ms": args.think_ms, "seed": args.seed,
                     "closed_loop": True},
        "phases": phases,
        "note": "Single local machine, closed-loop client; client-side latency includes the gateway hop.",
    }
    text = json.dumps(report, indent=2)
    if args.out:
        with open(args.out, "w") as fh:
            fh.write(text + "\n")
    print(text)
    for phase in phases:
        lat = phase["latency_ms"]
        print(f"{phase['phase']:>8}: n={phase['requests']:>5} err={phase['error_rate']:.1%} "
              f"p50={lat['p50']}ms p95={lat['p95']}ms p99={lat['p99']}ms", file=sys.stderr)


if __name__ == "__main__":
    main()
