import { useCallback, useEffect, useMemo, useState } from 'react';
import { api } from './api/client';
import { DEMO_MODE, DEMO_NOW } from './api/mode';
import type { IncidentList, Metrics, Status, Topology, TraceList } from './api/types';
import { IncidentView } from './components/IncidentPanel';
import { LatencyCharts, QueryDetails, TrafficCharts } from './components/MetricsPanels';
import { Panel } from './components/Panel';
import { ServiceMap } from './components/ServiceMap';
import { StatusBar } from './components/StatusBar';
import { Toolbar } from './components/Toolbar';
import { TraceDetailPanel, TraceSearch, TraceTable } from './components/TraceExplorer';
import { usePolled } from './hooks/usePolled';
import { serviceColor } from './lib/colors';
import { formatDateTime } from './lib/format';
import { staleReason } from './lib/staleness';
import { resolveRange, selectionKey, type TimeSelection } from './lib/time';
import { DashboardContext, type DashboardState } from './state/dashboard';

const REFRESH_MS = 10_000;
const TRACE_LIMIT = 50;
const SECTIONS = [
  ['incident', 'Incident'],
  ['topology', 'Map'],
  ['traffic', 'Traffic'],
  ['latency', 'Latency'],
  ['traces', 'Traces'],
] as const;

function traceFromHash(): string | null {
  const m = /^#trace=([0-9a-f]{16,32})$/i.exec(window.location.hash);
  return m?.[1]?.toLowerCase() ?? null;
}

export function App() {
  const [selection, setSelection] = useState<TimeSelection>({ kind: 'relative', preset: '15m' });
  const [live, setLive] = useState(!DEMO_MODE);
  const [selected, setSelected] = useState<string[]>([]);
  const [highlight, setHighlight] = useState<string | null>(null);
  const [hoverTime, setHoverTime] = useState<number | null>(null);
  const [refreshToken, setRefreshToken] = useState(0);
  const [openTraceId, setOpenTraceId] = useState<string | null>(traceFromHash);
  const [errorsOnly, setErrorsOnly] = useState(false);
  const [sort, setSort] = useState<'recent' | 'slowest'>('recent');
  const [now, setNow] = useState(() => DEMO_MODE ? DEMO_NOW : Date.now());

  const refreshIntervalMs = live && selection.kind === 'relative' ? REFRESH_MS : null;

  useEffect(() => {
    const timer = DEMO_MODE ? undefined : window.setInterval(() => setNow(Date.now()), 5000);
    const onHash = () => setOpenTraceId(traceFromHash());
    window.addEventListener('hashchange', onHash);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener('hashchange', onHash);
    };
  }, []);

  const status = usePolled<Status>('status', api.status, DEMO_MODE ? null : REFRESH_MS);
  const servicesRes = usePolled<{ services: string[] }>(`services-${refreshToken}`, api.services, DEMO_MODE ? null : 60_000);
  const services = useMemo(() => servicesRes.data?.services ?? [], [servicesRes.data]);

  const filterKey = selected.join(',');
  const key = `${selectionKey(selection)}|${filterKey}|${refreshToken}`;
  const range = useCallback(() => resolveRange(selection, DEMO_MODE ? DEMO_NOW : Date.now()), [selection]);

  const topology = usePolled<Topology>(`topo|${key}`, useCallback((s) => api.topology(range(), s), [range]), refreshIntervalMs);
  const metrics = usePolled<Metrics>(
    `metrics|${key}`,
    useCallback((s) => api.metrics(range(), filterKey ? filterKey.split(',') : [], s), [range, filterKey]),
    refreshIntervalMs,
  );
  const traces = usePolled<TraceList>(
    `traces|${key}|${errorsOnly}`,
    useCallback(
      (s) => api.traces(range(), filterKey ? filterKey.split(',') : [], errorsOnly, TRACE_LIMIT, s),
      [range, filterKey, errorsOnly],
    ),
    refreshIntervalMs,
  );

  const incidents = usePolled<IncidentList>(
    `incidents|${key}`,
    useCallback((s) => api.incidents(range(), s), [range]),
    refreshIntervalMs,
  );

  const openTrace = useCallback((id: string) => {
    window.history.replaceState(null, '', `#trace=${id}`);
    setOpenTraceId(id);
  }, []);
  const closeTrace = () => {
    window.history.replaceState(null, '', window.location.pathname + window.location.search);
    setOpenTraceId(null);
  };

  const state: DashboardState = {
    selection,
    setSelection,
    live,
    setLive,
    refreshIntervalMs,
    services,
    selected,
    setSelected,
    toggleService: (s) => setSelected((cur) => (cur.includes(s) ? cur.filter((x) => x !== s) : [...cur, s].sort())),
    highlight,
    setHighlight,
    hoverTime,
    setHoverTime,
    refreshToken,
    openTrace,
  };

  const staleFor = (p: { lastSuccessAt: number | undefined; error: Error | undefined }, latestSampleAt?: number | null) =>
    staleReason({
      now,
      lastSuccessAt: p.lastSuccessAt,
      refreshIntervalMs,
      refreshFailed: p.error !== undefined,
      ...(latestSampleAt !== undefined ? { latestSampleAt, sampleMaxAgeMs: 60_000 } : {}),
    });

  const shownRange = metrics.data?.window ?? traces.data?.window;
  const filterVisible = (t: Topology): Topology =>
    selected.length === 0
      ? t
      : {
          ...t,
          nodes: t.nodes.filter((n) => selected.includes(n.service) || t.edges.some((e) => isNeighbour(e, n.service))),
          edges: t.edges.filter((e) => selected.includes(e.source) || selected.includes(e.target)),
        };
  const isNeighbour = (e: { source: string; target: string }, s: string) =>
    (e.source === s && selected.includes(e.target)) || (e.target === s && selected.includes(e.source));

  return (
    <DashboardContext.Provider value={state}>
      <a className="skip-link" href="#traces">
        Skip to traces
      </a>
      <div className="topbar">
        {DEMO_MODE ? (
          <div className="demo-banner">
            <strong>Interactive demo · example data</strong>
            <a href="https://github.com/jromero158486/tracemind#run-locally">Run the live lab with Docker</a>
          </div>
        ) : null}
        <header className="app-header">
          <div className="brand">
            <h1>
              <span className="brand-mark" aria-hidden="true">
                {['gateway', 'checkout', 'catalog'].map((s) => (
                  <i key={s} style={{ background: serviceColor(s) }} />
                ))}
              </span>
              TraceMind <span className="brand-sub">console</span>
            </h1>
            {shownRange ? (
              <span className="window">
                {formatDateTime(shownRange.start)} – {formatDateTime(shownRange.end)}
              </span>
            ) : null}
          </div>
          <nav className="section-nav" aria-label="Sections">
            {SECTIONS.map(([id, label]) => (
              <a key={id} href={`#${id}`}>
                {label}
              </a>
            ))}
          </nav>
          <StatusBar status={status} />
        </header>
        <Toolbar onRefresh={() => setRefreshToken((t) => t + 1)} />
      </div>
      <main className="layout">
        <Panel
          id="incident"
          title="Incident"
          subtitle="Localised from traces + span metrics; the fault gauge is only the answer key"
          data={incidents.data}
          error={incidents.error}
          loading={incidents.loading}
          isEmpty={(l) => l.episodes.length === 0}
          empty={DEMO_MODE ? 'No example incidents in this range. Choose Last 15 minutes to see all five scenarios.' :
            <>
              No fault scenario was switched on in this range. Run one: <code>scripts/k6.sh incident timeout</code>
            </>
          }
          stale={staleFor(incidents)}
          onRetry={incidents.refresh}
        >
          {(l) => <IncidentView list={l} />}
        </Panel>
        <Panel
          id="topology"
          title="Service map"
          subtitle="Caller → callee, from parent/child span links"
          data={topology.data}
          error={topology.error}
          loading={topology.loading}
          isEmpty={(t) => t.nodes.length === 0}
          empty={DEMO_MODE ? 'No example traces in this time range. Widen the range.' : 'No traces in this time range. Send a request through the gateway (see the demo script) or widen the range.'}
          stale={staleFor(topology)}
          onRetry={topology.refresh}
        >
          {(t) => <ServiceMap topology={filterVisible(t)} />}
        </Panel>
        <Panel
          id="traffic"
          title="Traffic"
          subtitle="Server spans · a 4xx is not a server error (OpenTelemetry); client errors show on the map and in traces"
          data={metrics.data}
          error={metrics.error}
          loading={metrics.loading}
          isEmpty={(m) => Object.keys(m.services).length === 0}
          empty="Prometheus has no span-metric samples for the selected services in this range."
          stale={staleFor(metrics, metrics.data?.latestSampleAt)}
          onRetry={metrics.refresh}
          actions={metrics.data ? <QueryDetails metrics={metrics.data} /> : null}
        >
          {(m) => <TrafficCharts metrics={m} />}
        </Panel>
        <Panel
          id="latency"
          title="Latency percentiles"
          subtitle="Estimated from span-duration buckets · gaps = no requests"
          data={metrics.data}
          error={metrics.error}
          loading={metrics.loading}
          isEmpty={(m) => Object.keys(m.services).length === 0}
          empty="No latency histograms for the selected services in this range."
          stale={staleFor(metrics, metrics.data?.latestSampleAt)}
          onRetry={metrics.refresh}
        >
          {(m) => <LatencyCharts metrics={m} />}
        </Panel>
        <Panel
          id="traces"
          title="Traces"
          subtitle={
            traces.data
              ? `${traces.data.traces.length} traces${traces.data.truncated ? ` (limit ${traces.data.limit} reached; newest shown)` : ''}`
              : undefined
          }
          data={traces.data}
          error={traces.error}
          loading={traces.loading}
          isEmpty={(t) => t.traces.length === 0}
          empty={errorsOnly ? 'No traces with errors in this range.' : 'No traces in this range.'}
          stale={staleFor(traces)}
          onRetry={traces.refresh}
          actions={
            <div className="trace-controls">
              <label className="checkbox">
                <input type="checkbox" checked={errorsOnly} onChange={(e) => setErrorsOnly(e.target.checked)} />
                Errors only
              </label>
              <label>
                Sort{' '}
                <select value={sort} onChange={(e) => setSort(e.target.value as 'recent' | 'slowest')}>
                  <option value="recent">Most recent</option>
                  <option value="slowest">Slowest</option>
                </select>
              </label>
            </div>
          }
        >
          {(t) => <TraceTable list={t} onOpen={openTrace} sort={sort} />}
        </Panel>
        <div className="trace-search-row">
          <TraceSearch onOpen={openTrace} />
        </div>
        {openTraceId ? <TraceDetailPanel key={openTraceId} traceId={openTraceId} onClose={closeTrace} /> : null}
      </main>
    </DashboardContext.Provider>
  );
}
