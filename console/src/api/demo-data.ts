import type { Episode, IncidentAnalysis, PhaseName, PhaseView, ServicePhase, Span, TraceDetail, TraceSummary } from './types';
import { DEMO_NOW } from './mode';

export const DEMO_SERVICES = ['catalog', 'checkout', 'gateway'];
export const DEMO_START = DEMO_NOW - 6 * 60 * 60_000;
export const serviceBaseline: Record<string, { rate: number; p95: number; self: number }> = {
  gateway: { rate: 10, p95: 16, self: 2 },
  checkout: { rate: 8, p95: 12, self: 3 },
  catalog: { rate: 18, p95: 4, self: 5 },
};

interface Scenario {
  name: string;
  service: string;
  operation: string;
  delayMs: number;
  errorRatio: number;
}

export const scenarios: Scenario[] = [
  { name: 'slow-query', service: 'catalog', operation: 'db select_sales_30d_non_sargable', delayMs: 65, errorRatio: 0 },
  { name: 'n-plus-one', service: 'catalog', operation: 'db select_sales_30d', delayMs: 80, errorRatio: 0 },
  { name: 'timeout', service: 'catalog', operation: 'http post /api/products/{sku}/reservations', delayMs: 3000, errorRatio: 1 },
  { name: 'exception', service: 'checkout', operation: 'http post /api/orders', delayMs: 0, errorRatio: 0.4 },
  { name: 'pool-exhaustion', service: 'catalog', operation: 'db reserve_stock', delayMs: 1200, errorRatio: 0.3 },
];

export const episodes: Episode[] = scenarios.map((scenario, i) => ({
  scenario: scenario.name,
  service: scenario.service,
  start: DEMO_NOW - (180 + i * 120) * 1000,
  end: DEMO_NOW - (150 + i * 120) * 1000,
  active: false,
}));

export interface DemoTrace {
  summary: TraceSummary;
  detail: TraceDetail;
}

function makeTrace(index: number, startMs: number, scenario?: Scenario, fault = false): DemoTrace {
  const traceId = (index + 1).toString(16).padStart(32, '0');
  const requestId = `example-${index + 1}`;
  const direct = scenario?.name === 'slow-query' || scenario?.name === 'n-plus-one';
  const failed = fault && (index % 10) / 10 < (scenario?.errorRatio ?? 0);
  const delay = fault ? scenario?.delayMs ?? 0 : 0;
  const durationMs = 12 + delay + (index % 4);
  const rootStatus = failed ? scenario?.name === 'timeout' ? 504 : 502 : direct ? 200 : 201;
  const rootName = direct ? 'http get /api/products' : 'http post /api/checkout';
  const spans: Span[] = [];
  const add = (service: string, name: string, kind: Span['kind'], parent: string | null,
    offset: number, duration: number, error = false, httpStatus: number | null = null) => {
    const spanId = (spans.length + 1).toString(16).padStart(16, '0');
    spans.push({ traceId, spanId, parentSpanId: parent, service, name, kind,
      startUs: startMs * 1000 + Math.round(offset * 1000), durationUs: Math.round(duration * 1000),
      error, httpStatus, statusMessage: error ? 'Example failure' : null, requestId,
      attributes: { 'example.data': 'true', 'http.request.method': direct ? 'GET' : 'POST' } });
    return spanId;
  };
  const root = add('gateway', rootName, 'server', null, 0, durationMs, failed, rootStatus);
  if (direct) {
    const client = add('gateway', 'http get', 'client', root, 1, durationMs - 2);
    const catalog = add('catalog', rootName, 'server', client, 1.2, durationMs - 2.4, false, 200);
    add('catalog', 'db select_product', 'internal', catalog, 1.4, 0.4);
    const calls = fault && scenario?.name === 'n-plus-one' ? 8 : 1;
    const queryMs = (durationMs - 4) / calls;
    const query = fault ? scenario?.operation ?? 'db select_sales_30d' : 'db select_sales_30d';
    for (let i = 0; i < calls; i++) add('catalog', query, 'internal', catalog, 2 + i * queryMs, queryMs * 0.9);
  } else {
    const client = add('gateway', 'http post', 'client', root, 1, durationMs - 2, failed, rootStatus);
    const checkout = add('checkout', 'http post /api/orders', 'server', client, 1.2, durationMs - 2.4,
      failed, failed ? scenario?.name === 'exception' ? 500 : rootStatus : 201);
    const productCall = add('checkout', 'http get', 'client', checkout, 2, 2.5);
    const product = add('catalog', 'http get /api/products/{sku}', 'server', productCall, 2.2, 2, false, 200);
    add('catalog', 'db select_product', 'internal', product, 2.4, 1.2);
    if (!(failed && scenario?.name === 'exception')) {
      const reservationCall = add('checkout', 'http post', 'client', checkout, 5, delay + 3,
        failed, failed ? scenario?.name === 'pool-exhaustion' ? 503 : 504 : 200);
      const catalogError = failed && scenario?.name === 'pool-exhaustion';
      const reservation = add('catalog', 'http post /api/products/{sku}/reservations', 'server', reservationCall,
        5.2, delay + 2.5, catalogError, catalogError ? 503 : 200);
      add('catalog', 'db reserve_stock', 'internal', reservation, 5.4,
        scenario?.name === 'pool-exhaustion' && fault ? delay + 1.5 : 1, catalogError);
    }
  }
  const services = [...new Set(spans.map(s => s.service))];
  return {
    summary: { traceId, rootService: 'gateway', rootName, startUs: startMs * 1000,
      durationUs: durationMs * 1000, spanCount: spans.length, services,
      errorCount: spans.filter(s => s.error).length, httpStatus: rootStatus, requestId },
    detail: { traceId, startUs: startMs * 1000, durationUs: durationMs * 1000, services, spans, warnings: [] },
  };
}

const traceData: DemoTrace[] = [];
for (let time = DEMO_START + 15_000; time < DEMO_NOW; time += 30_000) {
  const active = episodes.find(e => time >= e.start && time < (e.end ?? DEMO_NOW));
  traceData.push(makeTrace(traceData.length, time, scenarios.find(s => s.name === active?.scenario), Boolean(active)));
}
for (const episode of episodes) {
  const scenario = scenarios.find(s => s.name === episode.scenario);
  for (const offset of [-35_000, 0, 40_000]) {
    for (let i = 0; i < 6; i++) traceData.push(makeTrace(traceData.length,
      episode.start + offset + i * 5000 + 1000, scenario, offset === 0));
  }
}
export const demoTraces = traceData.sort((a, b) => b.summary.startUs - a.summary.startUs);

function servicePhase(service: string, scenario: Scenario, fault: boolean): ServicePhase {
  const affected = service !== 'checkout' || !['slow-query', 'n-plus-one'].includes(scenario.name);
  const { p95, self } = serviceBaseline[service]!;
  const delay = fault ? scenario.delayMs : 0;
  const total = 10 + delay;
  const selfMs = self + (service === scenario.service ? delay : 0);
  const errors = fault && affected && (service !== 'catalog' || scenario.name === 'pool-exhaustion')
    ? scenario.errorRatio : 0;
  return { service, requests: 120, errorRatio: errors,
    p50Ms: (p95 + (affected ? delay : 0)) * 0.6, p95Ms: p95 + (affected ? delay : 0),
    p99Ms: (p95 + (affected ? delay : 0)) * 1.2, selfMsPerTrace: selfMs,
    shareOfTime: selfMs / total, errorOriginsPerTrace: errors };
}

export function incidentAnalysis(episode: Episode): IncidentAnalysis {
  const scenario = scenarios.find(s => s.name === episode.scenario)!;
  const makePhase = (name: PhaseName, offset: number): PhaseView => {
    const fault = name === 'fault';
    const start = episode.start + offset;
    const sampled = demoTraces.filter(t => t.summary.startUs >= start * 1000 && t.summary.startUs < (start + 30_000) * 1000);
    const errorIds = sampled.filter(t => t.summary.errorCount > 0).map(t => t.summary.traceId);
    const operation = !fault && scenario.name === 'slow-query' ? 'db select_sales_30d' : scenario.operation;
    return { name, window: { start, end: start + 30_000 }, complete: true, sampledTraces: sampled.length,
      services: DEMO_SERVICES.map(service => servicePhase(service, scenario, fault)),
      operations: [{ service: scenario.service, operation,
        selfMsPerTrace: fault ? scenario.delayMs + 2 : 2, callsPerTrace: fault && scenario.name === 'n-plus-one' ? 8 : 1 }],
      slowestTraces: [...sampled].sort((a, b) => b.summary.durationUs - a.summary.durationUs).slice(0, 3).map(t => t.summary.traceId),
      errorTraces: errorIds.slice(0, 3) };
  };
  const baseline = servicePhase(scenario.service, scenario, false).selfMsPerTrace!;
  return { scenario: scenario.name, injectedService: scenario.service,
    episode: { start: episode.start, end: episode.end! },
    phases: [makePhase('baseline', -35_000), makePhase('fault', 0), makePhase('after', 40_000)],
    latencySource: scenario.delayMs > 0 ? { service: scenario.service, operation: null, callee: null,
      measure: 'selfMsPerTrace', baseline, fault: baseline + scenario.delayMs, after: baseline } : null,
    operationSource: scenario.delayMs > 0 ? { service: scenario.service, operation: scenario.operation, callee: null,
      measure: 'selfMsPerTrace', baseline: scenario.name === 'slow-query' ? 0 : 2, fault: scenario.delayMs + 2, after: 2 } : null,
    errorSource: scenario.errorRatio > 0 ? { service: scenario.name === 'timeout' ? 'checkout' : scenario.service,
      operation: scenario.name === 'timeout' ? 'http post' : scenario.operation,
      callee: scenario.name === 'timeout' ? 'catalog' : null, measure: 'errorOriginsPerTrace',
      baseline: 0, fault: scenario.errorRatio, after: 0 } : null,
    queries: { dataset: 'Illustrative example data. No live queries were executed.' }, fetchedAt: DEMO_NOW };
}
