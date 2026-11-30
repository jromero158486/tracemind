#!/usr/bin/env bash
# Runs the k6 workload against the local Compose stack using the pinned grafana/k6 image.
#   scripts/k6.sh smoke
#   scripts/k6.sh load
#   scripts/k6.sh incident slow-query [phase-seconds] [rate]
# Writes the k6 summary JSON to artifacts/k6/<profile>[-<scenario>].json when K6_OUT_DIR is unset.
set -euo pipefail
cd "$(dirname "$0")/.."
profile="${1:-smoke}"
scenario="${2:-}"
phase="${3:-30}"
rate="${4:-20}"
out_dir="${K6_OUT_DIR:-artifacts/k6}"
name="$profile${scenario:+-$scenario}"
mkdir -p "$out_dir"
# The gateway only listens on 127.0.0.1, so k6 shares the host network namespace (Linux Docker).
docker run --rm --network host --user "$(id -u):$(id -g)" \
  -v "$PWD/load/k6:/scripts:ro" -v "$PWD/$out_dir:/out" \
  -e BASE_URL="${BASE_URL:-http://127.0.0.1:8080}" -e PROFILE="$profile" -e SCENARIO="${scenario:-slow-query}" \
  -e PHASE_SECONDS="$phase" -e RATE="$rate" -e SUMMARY_OUT="/out/$name.json" \
  grafana/k6:1.4.0 run --quiet --address "" /scripts/checkout.js
