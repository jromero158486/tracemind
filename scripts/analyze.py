#!/usr/bin/env python3
"""Runs the SQL analysis queries in sql/analysis against the Compose PostgreSQL and prints them as Markdown tables.

    python3 scripts/analyze.py                      # all queries, last 60 minutes
    python3 scripts/analyze.py --minutes 10 orphan_reservations
    python3 scripts/analyze.py --explain --out artifacts/sql/analysis.md

--explain adds EXPLAIN (ANALYZE, BUFFERS) for the slow-query scenario's faulty and fixed sales queries.
"""
import argparse
import csv
import io
import pathlib
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SQL_DIR = ROOT / "sql" / "analysis"
PSQL = ["docker", "compose", "exec", "-T", "postgres", "psql", "-U", "tracemind", "-d", "tracemind",
        "-v", "ON_ERROR_STOP=1", "-X", "-q"]

# Identical to ProductRepository.SALES_SQL / SALES_SQL_NON_SARGABLE, with the SKU inlined for EXPLAIN.
EXPLAINS = {
    "slow-query scenario (faulty): lower(sku) = lower(...)":
        "SELECT coalesce(sum(quantity), 0) FROM sales "
        "WHERE lower(sku) = lower('LAMP-001') AND sold_at >= now() - interval '30 days'",
    "slow-query fixed: sku = ...":
        "SELECT coalesce(sum(quantity), 0) FROM sales "
        "WHERE sku = 'LAMP-001' AND sold_at >= now() - interval '30 days'",
}


def psql(sql: str, minutes: int, fmt: str) -> str:
    args = PSQL + ["-c", f"SET tracemind.window_minutes = {int(minutes)}", "-f", "-"]
    if fmt == "csv":
        args.append("--csv")
    result = subprocess.run(args, input=sql, capture_output=True, text=True, cwd=ROOT)
    if result.returncode != 0:
        sys.exit(f"psql failed: {result.stderr.strip()}")
    return result.stdout


def markdown(csv_text: str) -> str:
    rows = list(csv.reader(io.StringIO(csv_text)))
    if not rows:
        return "_no output_"
    header, body = rows[0], rows[1:]
    if not body:
        return "_no rows_"
    out = ["| " + " | ".join(header) + " |", "|" + "---|" * len(header)]
    out += ["| " + " | ".join(c.replace("|", "\\|") for c in r) + " |" for r in body]
    return "\n".join(out)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("queries", nargs="*", help="query names (file stems in sql/analysis); default all")
    parser.add_argument("--minutes", type=int, default=60, help="analysis window (1-1440)")
    parser.add_argument("--explain", action="store_true", help="add EXPLAIN ANALYZE for the slow-query pair")
    parser.add_argument("--out", type=pathlib.Path, help="also write the Markdown report here")
    args = parser.parse_args()
    if not 1 <= args.minutes <= 1440:
        parser.error("--minutes must be 1-1440")
    files = sorted(SQL_DIR.glob("*.sql"))
    if args.queries:
        known = {f.stem: f for f in files}
        unknown = [q for q in args.queries if q not in known]
        if unknown:
            parser.error(f"unknown queries {unknown}; known: {sorted(known)}")
        files = [known[q] for q in args.queries]

    parts = [f"# SQL analysis (window: last {args.minutes} min)\n"]
    for f in files:
        comment = " ".join(line[3:] for line in f.read_text().splitlines() if line.startswith("-- ")
                           and not line.startswith("-- Window:"))
        parts.append(f"## {f.stem}\n\n{comment}\n\n{markdown(psql(f.read_text(), args.minutes, 'csv'))}\n")
    if args.explain:
        for title, sql in EXPLAINS.items():
            plan = psql(f"EXPLAIN (ANALYZE, BUFFERS, COSTS OFF) {sql};", args.minutes, "text")
            parts.append(f"## EXPLAIN — {title}\n\n```\n{plan.rstrip()}\n```\n")
    report = "\n".join(parts)
    print(report)
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(report)


if __name__ == "__main__":
    main()
