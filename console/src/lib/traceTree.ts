import type { Span } from '../api/types';

export interface TreeRow {
  span: Span;
  depth: number;
  childCount: number;
  orphan: boolean;
}

/** Depth-first rows (children ordered by start time); spans whose parent is missing are shown as extra roots. */
export function buildTree(spans: readonly Span[]): TreeRow[] {
  const byId = new Map(spans.map((s) => [s.spanId, s]));
  const children = new Map<string, Span[]>();
  const roots: Span[] = [];
  for (const span of spans) {
    if (span.parentSpanId && byId.has(span.parentSpanId)) {
      children.set(span.parentSpanId, [...(children.get(span.parentSpanId) ?? []), span]);
    } else {
      roots.push(span);
    }
  }
  const byStart = (a: Span, b: Span) => a.startUs - b.startUs || a.spanId.localeCompare(b.spanId);
  const rows: TreeRow[] = [];
  const seen = new Set<string>();
  const visit = (span: Span, depth: number) => {
    if (seen.has(span.spanId)) return;
    seen.add(span.spanId);
    const kids = (children.get(span.spanId) ?? []).sort(byStart);
    rows.push({ span, depth, childCount: kids.length, orphan: span.parentSpanId !== null && !byId.has(span.parentSpanId) });
    kids.forEach((k) => visit(k, depth + 1));
  };
  roots.sort(byStart).forEach((r) => visit(r, 0));
  return rows;
}

/** Cross-service hops in hierarchy order, e.g. ["gateway→checkout", "checkout→catalog"]. */
export function servicePath(spans: readonly Span[]): string[] {
  const byId = new Map(spans.map((s) => [s.spanId, s]));
  const hops: string[] = [];
  for (const row of buildTree(spans)) {
    const parent = row.span.parentSpanId ? byId.get(row.span.parentSpanId) : undefined;
    if (parent && parent.service !== row.span.service) {
      const hop = `${parent.service}→${row.span.service}`;
      if (!hops.includes(hop)) hops.push(hop);
    }
  }
  return hops;
}
