import type { ConsoleApi, RangeQuery } from './client';
import type { Metrics, ServiceMetrics, ServiceEdge, ServiceNode, Topology } from './types';
import { ApiError } from './errors';
import { DEMO_NOW } from './mode';
import { DEMO_SERVICES, DEMO_START, demoTraces, episodes, incidentAnalysis, scenarios, serviceBaseline } from './demo-data';

async function respond<T>(signal: AbortSignal, data: T): Promise<T> {
  if (signal.aborted) throw new DOMException('Request cancelled', 'AbortError');
  return data;
}

function tracesIn(range: RangeQuery) {
  return demoTraces.filter(t => t.summary.startUs >= range.start * 1000 && t.summary.startUs <= range.end * 1000);
}

function percentile(values: number[], q: number): number | null {
  if (!values.length) return null;
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.max(0, Math.ceil(sorted.length * q) - 1)]! / 1000;
}

function topology(range: RangeQuery): Topology {
  const traces = tracesIn(range);
  const nodes = new Map<string, { errors: number; durations: number[] }>();
  const edges = new Map<string, { source: string; target: string; errors: number; durations: number[] }>();
  for (const { detail } of traces) {
    const byId = new Map(detail.spans.map(s => [s.spanId, s]));
    for (const span of detail.spans.filter(s => s.kind === 'server')) {
      const node = nodes.get(span.service) ?? { errors: 0, durations: [] };
      node.durations.push(span.durationUs);
      if (span.error) node.errors++;
      nodes.set(span.service, node);
      const parent = span.parentSpanId ? byId.get(span.parentSpanId) : undefined;
      if (!parent || parent.service === span.service) continue;
      const key = `${parent.service}/${span.service}`;
      const edge = edges.get(key) ?? { source: parent.service, target: span.service, errors: 0, durations: [] };
      edge.durations.push(parent.durationUs);
      if (parent.error) edge.errors++;
      edges.set(key, edge);
    }
  }
  const nodeViews: ServiceNode[] = [...nodes].map(([service, n]) => ({ service,
    serverSpans: n.durations.length, serverErrors: n.errors, p50Ms: percentile(n.durations, 0.5), p95Ms: percentile(n.durations, 0.95) }));
  const edgeViews: ServiceEdge[] = [...edges.values()].map(e => ({ source: e.source, target: e.target,
    calls: e.durations.length, errors: e.errors, p50Ms: percentile(e.durations, 0.5), p95Ms: percentile(e.durations, 0.95) }));
  return { window: range, sampledTraces: traces.length, tracesPerServiceLimit: demoTraces.length,
    truncated: false, nodes: nodeViews, edges: edgeViews, fetchedAt: DEMO_NOW };
}

function metrics(range: RangeQuery, selected: string[]): Metrics {
  const services: Record<string, ServiceMetrics> = {};
  const start = Math.max(range.start, DEMO_START);
  const end = Math.min(range.end, DEMO_NOW);
  const step = Math.max(5000, Math.ceil((range.end - range.start) / 120 / 5000) * 5000);
  for (const service of DEMO_SERVICES.filter(s => !selected.length || selected.includes(s))) {
    if (start > end) continue;
    const series: ServiceMetrics = { requestRate: [], errorRatio: [], p50: [], p95: [], p99: [] };
    const baseline = serviceBaseline[service]!;
    for (let t = start; t <= end; t += step) {
      const episode = episodes.find(e => t >= e.start && t <= e.end!);
      const scenario = scenarios.find(s => s.name === episode?.scenario);
      const affected = scenario && (service !== 'checkout' || !['slow-query', 'n-plus-one'].includes(scenario.name));
      const wave = 1 + Math.sin((t - DEMO_START) / 27_000) * 0.08;
      const p95 = baseline.p95 * wave + (affected ? scenario.delayMs : 0);
      const errorRatio = affected && (service !== 'catalog' || scenario.name === 'pool-exhaustion') ? scenario.errorRatio : 0;
      series.requestRate.push({ t, v: baseline.rate * wave });
      series.errorRatio.push({ t, v: errorRatio });
      series.p50.push({ t, v: p95 * 0.6 });
      series.p95.push({ t, v: p95 });
      series.p99.push({ t, v: p95 * 1.2 });
    }
    services[service] = series;
  }
  return { window: range, stepSeconds: step / 1000, rateWindow: 'example data',
    queries: { dataset: 'Illustrative example data. No Prometheus query was executed.' },
    services, latestSampleAt: start <= end ? end : null, fetchedAt: DEMO_NOW };
}

export const demoApi: ConsoleApi = {
  status: signal => respond(signal, { jaeger: { up: false, latencyMs: 0, detail: 'Example data' },
    prometheus: { up: false, latencyMs: 0, detail: 'Example data' }, scrapeTargets: {}, checkedAt: DEMO_NOW }),
  services: signal => respond(signal, { services: [...DEMO_SERVICES] }),
  topology: (range, signal) => respond(signal, topology(range)),
  metrics: (range, services, signal) => respond(signal, metrics(range, services)),
  traces: (range, services, errorsOnly, limit, signal) => {
    const traces = tracesIn(range).map(t => t.summary)
      .filter(t => !services.length || t.services.some(s => services.includes(s)))
      .filter(t => !errorsOnly || t.errorCount > 0);
    return respond(signal, { window: range, limit, truncated: traces.length > limit,
      traces: traces.slice(0, limit), fetchedAt: DEMO_NOW });
  },
  trace: async (id, signal) => {
    const normalized = id.toLowerCase().padStart(32, '0');
    const trace = demoTraces.find(t => t.summary.traceId === normalized);
    if (!trace) throw new ApiError(404, 'trace_not_found', 'This trace is not in the demo dataset. Open one from the trace list.');
    return respond(signal, trace.detail);
  },
  incidents: (range, signal) => respond(signal, { window: range, resolutionMs: 5000,
    episodes: episodes.filter(e => e.start <= range.end && e.end! >= range.start), fetchedAt: DEMO_NOW }),
  incident: async (scenario, start, end, signal) => {
    const episode = episodes.find(e => e.scenario === scenario && e.start === start && e.end === end);
    if (!episode) throw new ApiError(404, 'incident_not_found', 'This episode is not in the demo dataset.');
    return respond(signal, incidentAnalysis(episode));
  },
};
