import { describe, expect, it } from 'vitest';
import type { Span } from '../api/types';
import { formatDurationUs, formatMs, formatPercent, shortId } from './format';
import { layeredLayout } from './graphLayout';
import { maxValue, valueAt, withGaps } from './series';
import { staleReason } from './staleness';
import { MINUTE, resolveRange, validateRange } from './time';
import { buildTree, servicePath } from './traceTree';
import { dodge, factor, orderServices, recovery } from './incident';

const span = (id: string, parent: string | null, service: string, startUs: number, durationUs = 10): Span => ({
  traceId: 't',
  spanId: id,
  parentSpanId: parent,
  service,
  name: `${service} op`,
  kind: 'server',
  startUs,
  durationUs,
  error: false,
  statusMessage: null,
  httpStatus: null,
  requestId: null,
  attributes: {},
});

describe('time ranges', () => {
  it('relative presets slide with now and are whole seconds', () => {
    const r = resolveRange({ kind: 'relative', preset: '15m' }, 1_000_000_500);
    expect(r.end).toBe(1_000_000_000);
    expect(r.end - r.start).toBe(15 * MINUTE);
  });
  it('validates custom ranges like the backend', () => {
    const now = 10 * 60 * MINUTE;
    expect(validateRange(now - 5 * MINUTE, now, now)).toBeNull();
    expect(validateRange(now, now - MINUTE, now)).toMatch(/at least 1 minute/);
    expect(validateRange(now - 7 * 60 * MINUTE, now, now)).toMatch(/6 hours/);
    expect(validateRange(now, now + 5 * MINUTE, now)).toMatch(/future/);
    expect(validateRange(Number.NaN, now, now)).toMatch(/both/);
  });
});

describe('formatting', () => {
  it('chooses sensible units', () => {
    expect(formatDurationUs(512)).toBe('512 µs');
    expect(formatDurationUs(28_700)).toBe('28.7 ms');
    expect(formatMs(1500)).toBe('1.50 s');
    expect(formatMs(null)).toBe('–');
    expect(formatPercent(0.0125)).toBe('1.25 %');
    expect(shortId('dd2a98e1e8cbc86d7dd2904d1eefd870')).toBe('dd2a98e1…d870');
  });
});

describe('series helpers', () => {
  const pts = [
    { t: 0, v: 1 },
    { t: 5000, v: 3 },
    { t: 30_000, v: 2 },
  ];
  it('breaks lines across missing samples', () => {
    const out = withGaps(pts, 5000);
    expect(out).toHaveLength(4);
    expect(out[2]).toEqual({ t: 10_000, v: null });
  });
  it('reads nearest values within a step', () => {
    expect(valueAt(pts, 4000, 5000)).toBe(3);
    expect(valueAt(pts, 18_000, 5000)).toBeNull();
    expect(maxValue([pts])).toBe(3);
  });
});

describe('layered layout', () => {
  it('places callees right of callers following the longest path', () => {
    const layout = layeredLayout(
      ['catalog', 'checkout', 'gateway'],
      [
        { source: 'gateway', target: 'checkout' },
        { source: 'checkout', target: 'catalog' },
        { source: 'gateway', target: 'catalog' },
      ],
    );
    const layer = (id: string) => layout.nodes.get(id)?.layer;
    expect([layer('gateway'), layer('checkout'), layer('catalog')]).toEqual([0, 1, 2]);
    expect(layout.nodes.get('catalog')!.x).toBeGreaterThan(layout.nodes.get('checkout')!.x);
  });
  it('terminates on cycles', () => {
    const layout = layeredLayout(['a', 'b'], [
      { source: 'a', target: 'b' },
      { source: 'b', target: 'a' },
    ]);
    expect(layout.nodes.size).toBe(2);
  });
});

describe('trace tree', () => {
  const spans = [
    span('c2', 'c', 'catalog', 30),
    span('r', null, 'gateway', 0, 100),
    span('c', 'r', 'checkout', 5, 80),
    span('c1', 'c', 'catalog', 10),
    span('x', 'missing', 'catalog', 50),
  ];
  it('orders depth-first by start time and flags orphans', () => {
    const rows = buildTree(spans);
    expect(rows.map((r) => `${r.span.spanId}:${r.depth}`)).toEqual(['r:0', 'c:1', 'c1:2', 'c2:2', 'x:0']);
    expect(rows.find((r) => r.span.spanId === 'x')?.orphan).toBe(true);
    expect(rows[1]?.childCount).toBe(2);
  });
  it('extracts the cross-service path', () => {
    expect(servicePath(spans)).toEqual(['gateway→checkout', 'checkout→catalog']);
  });
});

describe('staleness', () => {
  const base = { now: 100_000, lastSuccessAt: 90_000, refreshIntervalMs: 10_000, refreshFailed: false };
  it('is fresh after a recent successful refresh', () => {
    expect(staleReason(base)).toBeNull();
    expect(staleReason({ ...base, lastSuccessAt: undefined })).toBeNull();
  });
  it('reports failed refreshes, missed intervals and old samples', () => {
    expect(staleReason({ ...base, refreshFailed: true })).toMatch(/Refresh failed/);
    expect(staleReason({ ...base, lastSuccessAt: 50_000 })).toMatch(/No successful refresh/);
    expect(staleReason({ ...base, latestSampleAt: 20_000, sampleMaxAgeMs: 30_000 })).toMatch(/80 s old/);
    expect(staleReason({ ...base, refreshIntervalMs: null, lastSuccessAt: 0 })).toBeNull();
  });
});

describe('incident helpers', () => {
  const s = (p95Ms: number | null, errorRatio: number | null) => ({
    service: 'catalog',
    requests: 1,
    errorRatio,
    p50Ms: null,
    p95Ms,
    p99Ms: null,
    selfMsPerTrace: null,
    shareOfTime: null,
    errorOriginsPerTrace: null,
  });
  it('recovery allows 25 % or 5 ms of p95 drift and one point of errors', () => {
    expect(recovery(s(10, 0), s(15, 0))).toBe('recovered');
    expect(recovery(s(100, 0), s(124, 0.005))).toBe('recovered');
    expect(recovery(s(100, 0), s(130, 0))).toBe('degraded');
    expect(recovery(s(10, 0), s(10, 0.05))).toBe('degraded');
    expect(recovery(s(null, 0), s(10, 0))).toBe('unknown');
    expect(recovery(undefined, s(10, 0))).toBe('unknown');
  });
  it('orders services along the request path', () => {
    expect(orderServices(['catalog', 'zeta', 'gateway', 'alpha', 'checkout'])).toEqual([
      'gateway',
      'checkout',
      'catalog',
      'alpha',
      'zeta',
    ]);
  });
  it('shows a factor only for large rises', () => {
    expect(factor(2.6, 1830)).toBe('×704');
    expect(factor(1, 1.5)).toBe('');
    expect(factor(0, 30)).toBe('new');
    expect(factor(null, 3)).toBe('');
  });
});

describe('dodge', () => {
  it('keeps labels at least one gap apart and inside the chart', () => {
    const y = dodge(
      [
        { key: 'a', y: 100 },
        { key: 'b', y: 100 },
        { key: 'c', y: 104 },
      ],
      13,
      120,
    );
    expect([y.get('a'), y.get('b'), y.get('c')]).toEqual([94, 107, 120]);
    expect(
      dodge(
        [
          { key: 'a', y: 10 },
          { key: 'b', y: 60 },
        ],
        13,
        120,
      ).get('b'),
    ).toBe(60);
  });
});
