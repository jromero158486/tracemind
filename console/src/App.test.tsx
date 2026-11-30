import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import type {
  IncidentAnalysis,
  IncidentList,
  Metrics,
  PhaseView,
  Span,
  Status,
  Topology,
  TraceDetail,
  TraceList,
} from './api/types';

const NOW = Date.UTC(2026, 10, 2, 12, 0, 0);
const TRACE = 'dd2a98e1e8cbc86d7dd2904d1eefd870';
const ERR_TRACE = 'c538ff1792f2e99a396d4600411a5111';

const status: Status = {
  jaeger: { up: true, latencyMs: 3, detail: 'ok' },
  prometheus: { up: true, latencyMs: 2, detail: 'ok' },
  scrapeTargets: { gateway: 'up', checkout: 'up', catalog: 'up', 'otel-collector': 'up' },
  checkedAt: NOW,
};
const topology: Topology = {
  window: { start: NOW - 900_000, end: NOW },
  sampledTraces: 2,
  tracesPerServiceLimit: 100,
  truncated: false,
  nodes: [
    { service: 'catalog', serverSpans: 3, serverErrors: 1, p50Ms: 1.2, p95Ms: 3.4 },
    { service: 'checkout', serverSpans: 1, serverErrors: 0, p50Ms: 9, p95Ms: 9 },
    { service: 'gateway', serverSpans: 2, serverErrors: 1, p50Ms: 12, p95Ms: 20 },
  ],
  edges: [
    { source: 'gateway', target: 'checkout', calls: 1, errors: 0, p50Ms: 10, p95Ms: 10 },
    { source: 'checkout', target: 'catalog', calls: 2, errors: 0, p50Ms: 2, p95Ms: 3 },
    { source: 'gateway', target: 'catalog', calls: 1, errors: 1, p50Ms: 2, p95Ms: 2 },
  ],
  fetchedAt: NOW,
};
const pts = (vals: (number | null)[]) => vals.map((v, i) => ({ t: NOW - (vals.length - 1 - i) * 10_000, v }));
const svc = (rate: number) => ({
  requestRate: pts([rate, rate, null, rate]),
  errorRatio: pts([0, 0, null, 0.1]),
  p50: pts([1, 1, null, 2]),
  p95: pts([3, 3, null, 4]),
  p99: pts([5, 5, null, 6]),
});
const metrics: Metrics = {
  window: { start: NOW - 900_000, end: NOW },
  stepSeconds: 10,
  rateWindow: '1m',
  queries: { requestRate: 'sum by (service_name) (rate(x[1m]))' },
  services: { gateway: svc(1), checkout: svc(0.5), catalog: svc(1.5) },
  latestSampleAt: NOW,
  fetchedAt: NOW,
};
const traces: TraceList = {
  window: { start: NOW - 900_000, end: NOW },
  limit: 50,
  truncated: false,
  fetchedAt: NOW,
  traces: [
    { traceId: TRACE, rootService: 'gateway', rootName: 'http post /api/checkout', startUs: (NOW - 60_000) * 1000, durationUs: 28_700, spanCount: 7, services: ['catalog', 'checkout', 'gateway'], errorCount: 0, httpStatus: 201, requestId: 'demo' },
    { traceId: ERR_TRACE, rootService: 'gateway', rootName: 'http post /api/checkout', startUs: (NOW - 30_000) * 1000, durationUs: 4_100, spanCount: 3, services: ['catalog', 'gateway'], errorCount: 2, httpStatus: 404, requestId: 'demo-404' },
  ],
};
const span = (id: string, parent: string | null, service: string, kind: Span['kind'], start: number, dur: number): Span => ({
  traceId: TRACE, spanId: id, parentSpanId: parent, service, name: `${service} ${kind}`, kind,
  startUs: (NOW - 60_000) * 1000 + start, durationUs: dur, error: false, statusMessage: null, httpStatus: 200,
  requestId: kind === 'server' ? 'demo-m1-20261102-checkout' : null, attributes: { 'http.route': '/x' },
});
const detail: TraceDetail = {
  traceId: TRACE, startUs: (NOW - 60_000) * 1000, durationUs: 28_700, services: ['catalog', 'checkout', 'gateway'], warnings: [],
  spans: [
    span('g1', null, 'gateway', 'server', 0, 28_700),
    span('g2', 'g1', 'gateway', 'client', 1_000, 25_000),
    span('c1', 'g2', 'checkout', 'server', 1_500, 24_000),
    span('c2', 'c1', 'checkout', 'client', 2_000, 3_000),
    span('k1', 'c2', 'catalog', 'server', 2_200, 2_500),
  ],
};

const noIncidents: IncidentList = {
  window: { start: NOW - 900_000, end: NOW },
  resolutionMs: 5000,
  episodes: [],
  fetchedAt: NOW,
};
const EP_START = NOW - 300_000;
const EP_END = EP_START + 30_000;
const incidents: IncidentList = {
  ...noIncidents,
  episodes: [
    {
      scenario: 'timeout',
      service: 'catalog',
      start: EP_START,
      end: EP_END,
      active: false,
    },
    {
      scenario: 'exception',
      service: 'checkout',
      start: EP_START - 120_000,
      end: EP_START - 90_000,
      active: false,
    },
  ],
};
const sp = (service: string, p95Ms: number, errorRatio: number, selfMsPerTrace: number, shareOfTime: number) => ({
  service,
  requests: 100,
  errorRatio,
  p50Ms: p95Ms / 2,
  p95Ms,
  p99Ms: p95Ms * 1.2,
  selfMsPerTrace,
  shareOfTime,
  errorOriginsPerTrace: 0,
});
const ph = (name: PhaseView['name'], services: ReturnType<typeof sp>[], extra: Partial<PhaseView> = {}): PhaseView => ({
  name,
  window: { start: EP_START, end: EP_END },
  complete: true,
  sampledTraces: 160,
  services,
  operations: [
    {
      service: 'catalog',
      operation: 'http post /api/products/{sku}/reservations',
      selfMsPerTrace: name === 'fault' ? 1827 : 0.3,
      callsPerTrace: 0.4,
    },
  ],
  slowestTraces: [TRACE],
  errorTraces: [],
  ...extra,
});
const analysis: IncidentAnalysis = {
  scenario: 'timeout',
  injectedService: 'catalog',
  episode: { start: EP_START, end: EP_END },
  phases: [
    ph('baseline', [sp('gateway', 16, 0, 1.2, 0.2), sp('checkout', 6, 0, 1.7, 0.3), sp('catalog', 13, 0, 2.6, 0.5)]),
    ph(
      'fault',
      [sp('gateway', 4700, 0.41, 1.4, 0.001), sp('checkout', 4875, 1, 1.1, 0.001), sp('catalog', 4569, 0, 1830, 0.998)],
      { errorTraces: [ERR_TRACE] },
    ),
    ph('after', [sp('gateway', 17, 0, 1.2, 0.2), sp('checkout', 6, 0, 1.6, 0.3), sp('catalog', 13, 0, 2.9, 0.5)]),
  ],
  latencySource: {
    service: 'catalog',
    operation: null,
    callee: null,
    measure: 'selfMsPerTrace',
    baseline: 2.6,
    fault: 1830,
    after: 2.9,
  },
  operationSource: {
    service: 'catalog',
    operation: 'http post /api/products/{sku}/reservations',
    callee: null,
    measure: 'selfMsPerTrace',
    baseline: 0.3,
    fault: 1827,
    after: 0.3,
  },
  errorSource: {
    service: 'checkout',
    operation: 'http post',
    callee: 'catalog',
    measure: 'errorOriginsPerTrace',
    baseline: 0,
    fault: 0.61,
    after: 0,
  },
  queries: {},
  fetchedAt: NOW,
};

type Handler = (url: URL) => Response | Promise<Response>;
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
const routes = (overrides: Record<string, Handler> = {}): Handler => (url) => {
  const path = url.pathname;
  if (overrides[path]) return overrides[path](url);
  if (path === '/api/v1/status') return json(status);
  if (path === '/api/v1/services') return json({ services: ['catalog', 'checkout', 'gateway'] });
  if (path === '/api/v1/topology') return json(topology);
  if (path === '/api/v1/metrics') return json(metrics);
  if (path === '/api/v1/traces') return json(traces);
  if (path === '/api/v1/incidents') return json(noIncidents);
  if (path === `/api/v1/traces/${TRACE}`) return json(detail);
  return json({ error: 'trace_not_found', detail: 'No trace with that ID' }, 404);
};
let calls: URL[] = [];
function mockApi(handler: Handler) {
  calls = [];
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
    const url = new URL(String(input), 'http://localhost');
    calls.push(url);
    return handler(url);
  }));
}

beforeEach(() => {
  window.location.hash = '';
});
afterEach(() => {
  vi.unstubAllGlobals();
});

describe('dashboard', () => {
  it('renders map, charts and traces from the API', async () => {
    mockApi(routes());
    render(<App />);
    expect(await screen.findByTestId('node-gateway')).toBeInTheDocument();
    expect(screen.getByTestId('edge-gateway-checkout')).toBeInTheDocument();
    expect(screen.getByTestId('edge-checkout-catalog')).toBeInTheDocument();
    expect(await screen.findByTestId('chart-request-rate')).toBeInTheDocument();
    expect(screen.getByTestId('latency-catalog')).toBeInTheDocument();
    const table = await screen.findByTestId('trace-table');
    expect(within(table).getAllByRole('row')).toHaveLength(3);
    expect(within(table).getByText(/Error \(2 spans\)/)).toBeInTheDocument();
    expect(screen.getByTestId('status-bar')).toHaveTextContent('Scrape targets 4/4 up');
  });

  it('highlights a service across map, charts and trace rows', async () => {
    mockApi(routes());
    render(<App />);
    const node = await screen.findByTestId('node-checkout');
    await screen.findByTestId('trace-table');
    fireEvent.mouseEnter(node);
    expect(node).toHaveAttribute('data-highlighted', 'true');
    const rows = screen.getByTestId('trace-table').querySelectorAll('tbody tr');
    expect(rows[0]).not.toHaveClass('is-highlighted'); // ERR_TRACE (newest) never reached checkout
    expect(rows[1]).toHaveClass('is-highlighted');
    expect(screen.getByTestId('latency-checkout')).toHaveClass('is-highlighted');
    const checkoutLine = document.querySelector('[data-series="checkout-requestRate"]');
    expect(checkoutLine).toHaveAttribute('data-highlighted', 'true');
    fireEvent.mouseLeave(node);
    expect(node).toHaveAttribute('data-highlighted', 'false');
  });

  it('filters by service through the map and sends the filter to the API', async () => {
    mockApi(routes());
    const user = userEvent.setup();
    render(<App />);
    await user.click(await screen.findByTestId('node-checkout'));
    await waitFor(() =>
      expect(calls.some((u) => u.pathname === '/api/v1/metrics' && u.searchParams.get('services') === 'checkout')).toBe(true),
    );
    expect(calls.some((u) => u.pathname === '/api/v1/traces' && u.searchParams.get('services') === 'checkout')).toBe(true);
    expect(screen.getByRole('checkbox', { name: 'checkout' })).toBeChecked();
  });

  it('opens a trace and shows the span hierarchy with request IDs', async () => {
    mockApi(routes());
    const user = userEvent.setup();
    render(<App />);
    await user.click(await screen.findByRole('button', { name: /Open trace dd2a98e1/ }));
    const waterfall = await screen.findByTestId('waterfall');
    const depths = [...waterfall.querySelectorAll('tbody tr')].map((r) => `${r.getAttribute('data-service')}:${r.getAttribute('data-depth')}`);
    expect(depths).toEqual(['gateway:0', 'gateway:1', 'checkout:2', 'checkout:3', 'catalog:4']);
    expect(screen.getByTestId('service-path')).toHaveTextContent('gateway→checkout, checkout→catalog');
    expect(screen.getByTestId('request-ids')).toHaveTextContent('demo-m1-20261102-checkout');
    expect(window.location.hash).toBe(`#trace=${TRACE}`);
    await user.click(within(waterfall).getByRole('button', { name: 'catalog server' }));
    expect(screen.getByTestId('span-details')).toHaveTextContent('http.route');
  });

  it('validates trace IDs before searching and reports unknown traces', async () => {
    mockApi(routes());
    const user = userEvent.setup();
    render(<App />);
    const input = screen.getByLabelText('Trace ID');
    await user.type(input, 'not-a-trace');
    await user.click(screen.getByRole('button', { name: 'Open trace' }));
    expect(screen.getByRole('alert')).toHaveTextContent('16 or 32 hexadecimal');
    expect(calls.some((u) => u.pathname.startsWith('/api/v1/traces/'))).toBe(false);
    await user.clear(input);
    await user.type(input, 'ffffffffffffffffffffffffffffffff');
    await user.click(screen.getByRole('button', { name: 'Open trace' }));
    expect(await screen.findByText(/Could not load trace detail/)).toBeInTheDocument();
    expect(screen.getByText(/No trace with that ID/)).toBeInTheDocument();
  });

  it('shows empty states when there is no data', async () => {
    mockApi(
      routes({
        '/api/v1/topology': () => json({ ...topology, nodes: [], edges: [], sampledTraces: 0 }),
        '/api/v1/metrics': () => json({ ...metrics, services: {} }),
        '/api/v1/traces': () => json({ ...traces, traces: [] }),
      }),
    );
    render(<App />);
    expect(await screen.findByText(/No traces in this time range/)).toBeInTheDocument();
    expect(screen.getByText(/no span-metric samples/)).toBeInTheDocument();
    expect(screen.getByText('No traces in this range.')).toBeInTheDocument();
  });

  it('shows upstream errors with retry', async () => {
    let fail = true;
    mockApi(
      routes({
        '/api/v1/metrics': () =>
          fail ? json({ error: 'upstream_unavailable', upstream: 'prometheus', detail: 'Prometheus is unavailable' }, 502) : json(metrics),
      }),
    );
    const user = userEvent.setup();
    render(<App />);
    const traffic = await screen.findByRole('region', { name: 'Traffic' });
    expect(await within(traffic).findByRole('alert')).toHaveTextContent('prometheus: Prometheus is unavailable (HTTP 502)');
    fail = false;
    await user.click(within(traffic).getByRole('button', { name: 'Retry' }));
    expect(await screen.findByTestId('chart-request-rate')).toBeInTheDocument();
  });

  it('keeps data but marks it stale when a refresh fails', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      let fail = false;
      mockApi(routes({ '/api/v1/traces': () => (fail ? json({ error: 'upstream_timeout', upstream: 'jaeger', detail: 'Jaeger timed out' }, 504) : json(traces)) }));
      render(<App />);
      await screen.findByTestId('trace-table');
      fail = true;
      await act(async () => {
        await vi.advanceTimersByTimeAsync(10_500);
      });
      expect(await screen.findByTestId('traces-stale')).toHaveTextContent(/Refresh failed/);
      expect(screen.getByTestId('trace-table')).toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });

  it('rejects an invalid custom time range without querying', async () => {
    mockApi(routes());
    const user = userEvent.setup();
    render(<App />);
    await screen.findByTestId('trace-table');
    await user.selectOptions(screen.getByLabelText('Time range'), 'custom');
    const from = screen.getByLabelText('From');
    const to = screen.getByLabelText('To');
    fireEvent.change(from, { target: { value: '2026-11-02T10:00' } });
    fireEvent.change(to, { target: { value: '2026-11-02T10:00' } });
    const before = calls.length;
    await user.click(screen.getByRole('button', { name: 'Apply' }));
    expect(screen.getByRole('alert')).toHaveTextContent('at least 1 minute');
    expect(calls.length).toBe(before);
  });

  it('shows the empty incident state when no scenario ran', async () => {
    mockApi(routes());
    render(<App />);
    const panel = await screen.findByRole('region', { name: 'Incident' });
    expect(await within(panel).findByText(/No fault scenario was switched on/)).toBeInTheDocument();
  });

  it('localises the newest episode and compares before, during and after', async () => {
    mockApi(
      routes({
        '/api/v1/incidents': () => json(incidents),
        '/api/v1/incidents/analysis': () => json(analysis),
      }),
    );
    render(<App />);
    const verdict = await screen.findByTestId('incident-verdict');
    expect(screen.getByTestId('verdict-latency')).toHaveAttribute('data-service', 'catalog');
    expect(screen.getByTestId('verdict-errors')).toHaveAttribute('data-service', 'checkout');
    expect(screen.getByTestId('verdict-errors')).toHaveTextContent('http post → catalog');
    expect(verdict).toHaveTextContent('localised ✓');
    const req = calls.find((u) => u.pathname === '/api/v1/incidents/analysis');
    expect(req?.searchParams.get('scenario')).toBe('timeout');
    expect(req?.searchParams.get('start')).toBe(String(EP_START));
    expect(req?.searchParams.get('end')).toBe(String(EP_END));
    expect(screen.getByTestId('slope-p95-catalog')).toHaveAttribute('data-values', '13.0000,4569.0000,13.0000');
    expect(screen.getByTestId('recovery-catalog')).toHaveAttribute('data-recovery', 'recovered');
    expect(screen.getByTestId('timebar-fault').querySelector('[data-service="catalog"]')).toHaveTextContent(
      'catalog 100%',
    );
    expect(screen.getByTestId('incident-operations')).toHaveTextContent('×');
  });

  it('switches episodes and opens a fault trace in the explorer', async () => {
    const user = userEvent.setup();
    mockApi(
      routes({
        '/api/v1/incidents': () => json(incidents),
        '/api/v1/incidents/analysis': () => json(analysis),
      }),
    );
    render(<App />);
    await screen.findByTestId('incident-verdict');
    await user.click(screen.getByTestId('episode-exception'));
    expect(screen.getByTestId('episode-exception')).toHaveAttribute('aria-pressed', 'true');
    await waitFor(() =>
      expect(
        calls.some(
          (u) => u.pathname === '/api/v1/incidents/analysis' && u.searchParams.get('scenario') === 'exception',
        ),
      ).toBe(true),
    );
    const traceButton = await within(await screen.findByTestId('incident-traces')).findByRole('button', {
      name: /dd2a98e1/,
    });
    await user.click(traceButton);
    await waitFor(() => expect(document.getElementById('trace-detail')).not.toBeNull());
  });
});
