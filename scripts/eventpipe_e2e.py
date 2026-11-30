#!/usr/bin/env python3
"""End-to-end check of the eventpipe link against the stack started with docker-compose.eventpipe.yml.

Switches on the `exception` scenario, sends checkouts, then checks in eventpipe's read API and in Jaeger that:
  * every failed checkout produced one checkout event and one gateway event carrying its trace_id and request_id;
  * the checkout events form a single issue (grouping by exception type + in-app frames, not by message);
  * successful requests produced no events;
  * the failing span in Jaeger carries `eventpipe.event_id` pointing back to the event.
Exit code 0 only if every check passes. Standard library only.
"""

from __future__ import annotations

import argparse
import json
import sys
import time
import urllib.error
import urllib.request
import uuid

SKUS = ["LAMP-001", "MUG-002", "BOOK-003", "CABLE-004", "CHAIR-005"]


def http(method: str, url: str, body: dict | None = None, headers: dict | None = None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(
        url, data=data, method=method, headers={"Content-Type": "application/json", **(headers or {})}
    )
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            return resp.status, dict(resp.headers), resp.read()
    except urllib.error.HTTPError as err:
        return err.code, dict(err.headers), err.read()


def find_tag(node, key: str):
    """First value of tag/attribute `key` anywhere in a Jaeger trace payload."""
    if isinstance(node, dict):
        if node.get("key") == key and "value" in node:
            return node["value"]
        for v in node.values():
            found = find_tag(v, key)
            if found is not None:
                return found
    elif isinstance(node, list):
        for v in node:
            found = find_tag(v, key)
            if found is not None:
                return found
    return None


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--gateway", default="http://127.0.0.1:8080")
    ap.add_argument("--eventpipe", default="http://127.0.0.1:8000")
    ap.add_argument("--jaeger", default="http://127.0.0.1:16686")
    ap.add_argument("--project", default="1")
    ap.add_argument("--key", default="tracemind-local")
    ap.add_argument("--requests", type=int, default=30)
    args = ap.parse_args()
    auth = {"X-EventPipe-Auth": f"EventPipe key={args.key}"}

    http("DELETE", f"{args.gateway}/api/lab/scenarios")
    code, _, _ = http("POST", f"{args.gateway}/api/lab/scenarios/exception", {"durationSeconds": 60})
    if code != 200:
        print(f"could not switch on the exception scenario (HTTP {code})")
        return 2
    failed: dict[str, str] = {}
    ok: dict[str, str] = {}
    try:
        for i in range(args.requests):
            rid = f"m6-e2e-{uuid.uuid4().hex[:12]}"
            code, headers, _ = http(
                "POST",
                f"{args.gateway}/api/checkout",
                {"sku": SKUS[i % len(SKUS)], "quantity": 1},
                {"X-Request-Id": rid},
            )
            trace_id = {k.lower(): v for k, v in headers.items()}.get("x-trace-id")
            if trace_id:
                (failed if code >= 500 else ok)[trace_id] = rid
    finally:
        http("DELETE", f"{args.gateway}/api/lab/scenarios")
    print(f"checkouts: {len(failed)} failed (5xx), {len(ok)} succeeded")

    events: list[dict] = []
    issues: list[dict] = []
    deadline = time.time() + 30
    while time.time() < deadline:
        code, _, raw = http("GET", f"{args.eventpipe}/api/{args.project}/issues/", headers=auth)
        if code != 200:
            print(f"eventpipe issues: HTTP {code}")
            return 2
        issues = json.loads(raw)
        events = []
        for issue in issues:
            _, _, raw = http("GET", f"{args.eventpipe}/api/{args.project}/issues/{issue['id']}/events/", headers=auth)
            for e in json.loads(raw):
                events.append({"issue": issue, **e["event"]})
        ours = [e for e in events if e.get("tags", {}).get("trace_id") in failed]
        if len(ours) >= 2 * len(failed):
            break
        time.sleep(1)

    by_trace: dict[str, dict[str, dict]] = {}
    for e in events:
        tid = e.get("tags", {}).get("trace_id")
        if tid in failed or tid in ok:
            by_trace.setdefault(tid, {})[e["tags"].get("service", "?")] = e

    checks: list[tuple[str, bool]] = []
    checks.append(("the scenario made some checkouts fail and some succeed", bool(failed) and bool(ok)))
    checks.append(
        (
            "every failed checkout has a checkout and a gateway event with its trace_id",
            all({"checkout", "gateway"} <= by_trace.get(t, {}).keys() for t in failed),
        )
    )
    checks.append(
        (
            "the events carry the request_id of their request",
            all(e["tags"].get("request_id") == failed[t] for t in failed for e in by_trace.get(t, {}).values()),
        )
    )
    checkout_issues = {by_trace[t]["checkout"]["issue"]["id"] for t in failed if "checkout" in by_trace.get(t, {})}
    checks.append(("all checkout events are one issue", len(checkout_issues) == 1))
    title = next((i["title"] for i in issues if i["id"] in checkout_issues), "")
    checks.append((f"that issue is the pricing bug ({title!r})", title.startswith("ArithmeticException")))
    checks.append(("successful checkouts produced no events", not any(t in ok for t in by_trace)))

    sample = next(iter(failed), None)
    linked = False
    if sample and "checkout" in by_trace.get(sample, {}):
        want = by_trace[sample]["checkout"]["event_id"]
        for _ in range(15):
            code, _, raw = http("GET", f"{args.jaeger}/api/traces/{sample}")
            if code == 200 and find_tag(json.loads(raw), "eventpipe.event_id") is not None:
                trace = json.loads(raw)
                values = set()

                def collect(node):
                    if isinstance(node, dict):
                        if node.get("key") == "eventpipe.event_id":
                            values.add(node.get("value"))
                        for v in node.values():
                            collect(v)
                    elif isinstance(node, list):
                        for v in node:
                            collect(v)

                collect(trace)
                linked = want in values
                break
            time.sleep(1)
    checks.append(("the checkout span in Jaeger links back to its eventpipe event", linked))

    if sample and "checkout" in by_trace.get(sample, {}):
        e = by_trace[sample]["checkout"]
        frames = e["exception"]["values"][-1]["stacktrace"]["frames"]
        in_app = [f"{f['module']}.{f['function']}" for f in frames if f.get("in_app")]
        print(f"sample trace {sample}: issue {e['issue']['id']} {e['issue']['title']!r}, culprit {e['issue'].get('culprit')!r}")
        print(f"  in-app frames (innermost last): {in_app[-3:]}")
        print(f"  {e.get('extra', {}).get('jaeger_url')}")
    for name, passed in checks:
        print(f"  [{'PASS' if passed else 'FAIL'}] {name}")
    return 0 if all(p for _, p in checks) else 1


if __name__ == "__main__":
    sys.exit(main())
