import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { demoApi } from './demo';
import { DEMO_NOW } from './mode';

const range = { start: DEMO_NOW - 900_000, end: DEMO_NOW };
const signal = () => new AbortController().signal;

describe('public demo data', () => {
  beforeEach(() => vi.stubGlobal('fetch', vi.fn(() => {
    throw new Error('The public demo must not contact a backend');
  })));
  afterEach(() => {
    expect(fetch).not.toHaveBeenCalled();
    vi.unstubAllGlobals();
  });

  it.each(['slow-query', 'n-plus-one', 'timeout', 'exception', 'pool-exhaustion'])(
    'opens %s with all three phases and working trace links', async (scenario) => {
      const list = await demoApi.incidents(range, signal());
      expect(list.episodes).toHaveLength(5);
      const episode = list.episodes.find((item) => item.scenario === scenario)!;
      expect(episode).toBeDefined();
      const analysis = await demoApi.incident(scenario, episode.start, episode.end!, signal());
      expect(analysis.scenario).toBe(scenario);
      expect(analysis.phases.map((phase) => phase.name)).toEqual(['baseline', 'fault', 'after']);
      for (const phase of analysis.phases) {
        expect(phase.complete).toBe(true);
        expect(phase.sampledTraces).toBeGreaterThan(0);
        expect(phase.slowestTraces.length).toBeGreaterThan(0);
        for (const id of [...phase.slowestTraces, ...phase.errorTraces]) {
          const trace = await demoApi.trace(id, signal());
          expect(trace.traceId).toBe(id);
          expect(trace.spans.length).toBeGreaterThan(0);
        }
      }
    },
  );

  it('filters traces by service and errors and honours the result limit', async () => {
    const list = await demoApi.traces(range, ['checkout'], true, 3, signal());
    expect(list.traces).toHaveLength(3);
    for (const trace of list.traces) {
      expect(trace.services).toContain('checkout');
      expect(trace.errorCount).toBeGreaterThan(0);
      expect(trace.startUs / 1000).toBeGreaterThanOrEqual(range.start);
      expect(trace.startUs / 1000).toBeLessThanOrEqual(range.end);
    }
  });

  it('serves topology and filtered metrics without Jaeger or Prometheus', async () => {
    const topology = await demoApi.topology(range, signal());
    expect(topology.nodes.map((node) => node.service).sort()).toEqual(['catalog', 'checkout', 'gateway']);
    expect(topology.edges.length).toBeGreaterThan(0);
    const metrics = await demoApi.metrics(range, ['catalog'], signal());
    expect(Object.keys(metrics.services)).toEqual(['catalog']);
    expect(metrics.services.catalog!.p95.length).toBeGreaterThan(0);
    expect(metrics.queries.dataset).toContain('example data');
  });

  it('returns an empty result outside the example-data window', async () => {
    const future = { start: DEMO_NOW + 1000, end: DEMO_NOW + 60_000 };
    expect((await demoApi.traces(future, [], false, 50, signal())).traces).toEqual([]);
    expect((await demoApi.incidents(future, signal())).episodes).toEqual([]);
    expect((await demoApi.metrics(future, [], signal())).latestSampleAt).toBeNull();
  });
});
