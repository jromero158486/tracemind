#!/usr/bin/env python3
"""Sends a steady, reproducible mix of real requests through the gateway so the console has data to show.

Mix per request (seeded RNG): 70 % checkout of a known SKU, 15 % product lookup, 10 % product list,
5 % checkout of an unknown SKU (expected 404 -> error spans). This is demo load, not a benchmark.

    python3 scripts/generate_traffic.py --duration 120 --rate 4
"""
import argparse
import json
import random
import sys
import time
import urllib.error
import urllib.request
from collections import Counter

SKUS = ["LAMP-001", "MUG-002", "BOOK-003", "CABLE-004", "CHAIR-005"]


def call(base: str, method: str, path: str, body: dict | None, request_id: str) -> int:
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, method=method)
    req.add_header("X-Request-Id", request_id)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            resp.read()
            return resp.status
    except urllib.error.HTTPError as e:
        return e.code
    except (urllib.error.URLError, TimeoutError):
        return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--gateway", default="http://127.0.0.1:8080")
    ap.add_argument("--duration", type=float, default=60, help="seconds")
    ap.add_argument("--rate", type=float, default=4, help="requests per second")
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()
    if not (0 < args.rate <= 50 and 0 < args.duration <= 3600):
        ap.error("rate must be in (0, 50] and duration in (0, 3600]")

    rng = random.Random(args.seed)
    stats: Counter[str] = Counter()
    interval = 1.0 / args.rate
    start = time.monotonic()
    n = 0
    while time.monotonic() - start < args.duration:
        n += 1
        rid = f"traffic-{args.seed}-{n:06d}"
        r = rng.random()
        if r < 0.70:
            kind, status = "checkout", call(args.gateway, "POST", "/api/checkout", {"sku": rng.choice(SKUS), "quantity": 1}, rid)
        elif r < 0.85:
            kind, status = "product", call(args.gateway, "GET", f"/api/products/{rng.choice(SKUS)}", None, rid)
        elif r < 0.95:
            kind, status = "products", call(args.gateway, "GET", "/api/products", None, rid)
        else:
            kind, status = "unknown-sku", call(args.gateway, "POST", "/api/checkout", {"sku": "NOPE-999", "quantity": 1}, rid)
        stats[f"{kind} {status}"] += 1
        next_at = start + n * interval
        time.sleep(max(0.0, next_at - time.monotonic()))
    elapsed = time.monotonic() - start
    print(json.dumps({"requests": n, "elapsed_s": round(elapsed, 1), "by_kind_status": dict(sorted(stats.items()))}, indent=2))
    return 1 if stats.get("checkout 0") or stats.get("product 0") else 0


if __name__ == "__main__":
    sys.exit(main())
