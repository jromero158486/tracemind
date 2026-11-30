#!/usr/bin/env python3
"""End-to-end smoke check against the running Docker Compose lab (stdlib only).

Sends one checkout request through the gateway, then polls the Jaeger query API until the trace
contains spans from gateway, checkout and catalog, and verifies the cross-service parent links and the
request-ID tag. Exits non-zero on any failure. Writes the raw trace to artifacts/smoke/ (git-ignored).
"""
from __future__ import annotations

import argparse
import json
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path


def http(method: str, url: str, body: dict | None = None, headers: dict | None = None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, dict(resp.headers), resp.read().decode()
    except urllib.error.HTTPError as err:
        return err.code, dict(err.headers), err.read().decode()


def parse_trace(payload: dict) -> list[dict]:
    data = payload.get("data") or []
    if not data:
        return []
    trace = data[0]
    services = {pid: p["serviceName"] for pid, p in trace.get("processes", {}).items()}
    spans = []
    for s in trace.get("spans", []):
        tags = {t["key"]: str(t["value"]) for t in s.get("tags", [])}
        parent = next((r["spanID"] for r in s.get("references", []) if r.get("refType") == "CHILD_OF"), None)
        spans.append({"id": s["spanID"], "parent": parent, "service": services.get(s["processID"]),
                      "kind": tags.get("span.kind", ""), "name": s["operationName"],
                      "duration_us": s.get("duration"), "tags": tags})
    return spans


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--gateway", default="http://127.0.0.1:8080")
    ap.add_argument("--jaeger", default="http://127.0.0.1:16686")
    ap.add_argument("--timeout", type=float, default=30.0)
    ap.add_argument("--out", default="artifacts/smoke")
    args = ap.parse_args()

    request_id = f"smoke-{uuid.uuid4()}"
    body = {"sku": "LAMP-001", "quantity": 1}
    print(f"POST {args.gateway}/api/checkout {json.dumps(body)}  X-Request-Id: {request_id}")
    status, headers, text = http("POST", f"{args.gateway}/api/checkout", body, {"X-Request-Id": request_id})
    headers = {k.lower(): v for k, v in headers.items()}
    print(f"-> HTTP {status} {text}")
    if status != 201:
        print("FAIL: checkout did not return 201", file=sys.stderr)
        return 1
    if headers.get("x-request-id") != request_id:
        print("FAIL: X-Request-Id not echoed", file=sys.stderr)
        return 1
    trace_id = headers.get("x-trace-id")
    if not trace_id:
        print("FAIL: no X-Trace-Id response header", file=sys.stderr)
        return 1

    deadline = time.monotonic() + args.timeout
    spans: list[dict] = []
    payload: dict = {}
    while time.monotonic() < deadline:
        code, _, raw = http("GET", f"{args.jaeger}/api/traces/{trace_id}")
        if code == 200:
            payload = json.loads(raw)
            spans = parse_trace(payload)
            # Each service flushes its span batch independently; wait for every service's server span.
            if {s["service"] for s in spans if s["kind"] == "server"} >= {"gateway", "checkout", "catalog"}:
                break
        time.sleep(1)

    by_id = {s["id"]: s for s in spans}
    servers = [s for s in spans if s["kind"] == "server"]
    links = sorted({(by_id[s["parent"]]["service"], s["service"]) for s in servers
                    if s["parent"] in by_id and by_id[s["parent"]]["service"] != s["service"]})
    checks = {
        "trace has spans from gateway, checkout, catalog": {s["service"] for s in spans} >= {"gateway", "checkout", "catalog"},
        "cross-service link gateway -> checkout": ("gateway", "checkout") in links,
        "cross-service link checkout -> catalog": ("checkout", "catalog") in links,
        "all server spans tagged app.request_id": bool(servers) and all(s["tags"].get("app.request_id") == request_id for s in servers),
    }

    print(f"\ntrace {trace_id}: {len(spans)} spans")
    for s in sorted(spans, key=lambda s: (s["service"] or "", s["kind"])):
        print(f"  {s['service']:<9} {s['kind']:<7} {s['name']:<40} {s['duration_us']} us")
    print()
    for name, ok in checks.items():
        print(f"  [{'PASS' if ok else 'FAIL'}] {name}")
    print(f"\nJaeger UI: {args.jaeger}/trace/{trace_id}")

    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    (out / f"trace-{trace_id}.json").write_text(json.dumps(payload, indent=2))
    return 0 if all(checks.values()) else 1


if __name__ == "__main__":
    sys.exit(main())
