import { useCallback, useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { api } from '../api/client';
import type { Span, TraceDetail as Detail, TraceList } from '../api/types';
import { usePolled } from '../hooks/usePolled';
import { serviceColor } from '../lib/colors';
import { formatDateTime, formatDurationUs, shortId } from '../lib/format';
import { buildTree, servicePath } from '../lib/traceTree';
import { useDashboard } from '../state/dashboard';
import { Panel } from './Panel';

const TRACE_ID = /^(?:[0-9a-f]{16}|[0-9a-f]{32})$/i;

export function TraceSearch({ onOpen }: { onOpen: (id: string) => void }) {
  const inputId = useId();
  const [value, setValue] = useState('');
  const [problem, setProblem] = useState<string | null>(null);
  const submit = (e: FormEvent) => {
    e.preventDefault();
    const id = value.trim();
    if (!TRACE_ID.test(id)) {
      setProblem('A trace ID has 16 or 32 hexadecimal characters.');
      return;
    }
    setProblem(null);
    onOpen(id.toLowerCase());
  };
  return (
    <form className="trace-search" onSubmit={submit} role="search" aria-label="Find trace by ID">
      <label htmlFor={inputId}>Trace ID</label>
      <input
        id={inputId}
        value={value}
        onChange={(e) => setValue(e.target.value)}
        placeholder="e.g. dd2a98e1e8cbc86d7dd2904d1eefd870"
        spellCheck={false}
        autoComplete="off"
        aria-invalid={problem !== null}
        aria-describedby={problem ? `${inputId}-error` : undefined}
      />
      <button type="submit">Open trace</button>
      {problem ? (
        <span className="field-error" id={`${inputId}-error`} role="alert">
          {problem}
        </span>
      ) : null}
    </form>
  );
}

export function TraceTable({ list, onOpen, sort }: { list: TraceList; onOpen: (id: string) => void; sort: 'recent' | 'slowest' }) {
  const d = useDashboard();
  const traces = [...list.traces].sort((a, b) => (sort === 'recent' ? b.startUs - a.startUs : b.durationUs - a.durationUs));
  const longest = Math.max(1, ...list.traces.map((t) => t.durationUs));
  return (
    <div className="table-scroll trace-table-scroll">
      <table className="data-table trace-table" data-testid="trace-table">
        <caption className="sr-only">Traces in the selected range</caption>
        <thead>
          <tr>
            <th scope="col">Trace</th>
            <th scope="col">Start</th>
            <th scope="col">Root operation</th>
            <th scope="col">Services</th>
            <th scope="col">Duration</th>
            <th scope="col">Spans</th>
            <th scope="col">Status</th>
          </tr>
        </thead>
        <tbody>
          {traces.map((t) => (
            <tr
              key={t.traceId}
              className={d.highlight && t.services.includes(d.highlight) ? 'is-highlighted' : undefined}
              data-trace-id={t.traceId}
              data-services={t.services.join(' ')}
            >
              <th scope="row">
                <button
                  type="button"
                  className="link-button mono"
                  aria-label={`Open trace ${t.traceId}`}
                  title={t.traceId}
                  onClick={() => onOpen(t.traceId)}
                >
                  {shortId(t.traceId)}
                </button>
              </th>
              <td>{formatDateTime(t.startUs / 1000)}</td>
              <td>
                {t.rootService}: {t.rootName}
              </td>
              <td>
                <ServiceChips services={t.services} />
              </td>
              <td className="num">
                <span className="dur-cell">
                  {formatDurationUs(t.durationUs)}
                  <span className={`dur-bar ${t.errorCount > 0 ? 'is-error' : ''}`} aria-hidden="true">
                    <span style={{ width: `${Math.max(2, (t.durationUs / longest) * 100)}%` }} />
                  </span>
                </span>
              </td>
              <td className="num">{t.spanCount}</td>
              <td>
                <StatusBadge error={t.errorCount > 0} httpStatus={t.httpStatus} errorCount={t.errorCount} />
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

function ServiceChips({ services }: { services: string[] }) {
  const d = useDashboard();
  return (
    <span className="chips">
      {services.map((s) => (
        <span
          key={s}
          className={`chip small ${d.highlight === s ? 'is-highlighted' : ''}`}
          onMouseEnter={() => d.setHighlight(s)}
          onMouseLeave={() => d.setHighlight(null)}
        >
          <span className="swatch" aria-hidden="true" style={{ background: serviceColor(s, d.services) }} />
          {s}
        </span>
      ))}
    </span>
  );
}

function StatusBadge({ error, httpStatus, errorCount }: { error: boolean; httpStatus: number | null; errorCount?: number }) {
  return (
    <span className={`badge ${error ? 'badge-error' : 'badge-ok'}`}>
      {error ? `▲ Error${errorCount && errorCount > 1 ? ` (${errorCount} spans)` : ''}` : 'OK'}
      {httpStatus ? ` · HTTP ${httpStatus}` : ''}
    </span>
  );
}

export function TraceDetailPanel({ traceId, onClose }: { traceId: string; onClose: () => void }) {
  const fetcher = useCallback((signal: AbortSignal) => api.trace(traceId, signal), [traceId]);
  const detail = usePolled<Detail>(`trace-${traceId}`, fetcher, null);
  const anchor = useRef<HTMLDivElement>(null);
  useEffect(() => {
    anchor.current?.scrollIntoView({ block: 'start', behavior: 'smooth' });
  }, [traceId]);
  return (
    <div ref={anchor} className="trace-detail-anchor">
    <Panel
      id="trace-detail"
      title="Trace detail"
      subtitle={<span className="mono">{traceId}</span>}
      data={detail.data}
      error={detail.error}
      loading={detail.loading}
      isEmpty={(t) => t.spans.length === 0}
      empty="The trace has no spans."
      stale={null}
      onRetry={detail.refresh}
      actions={
        <>
          <button type="button" onClick={detail.refresh} title="Spans can arrive in Jaeger a few seconds after the request">
            Reload
          </button>
          <button type="button" onClick={onClose}>
            Close
          </button>
        </>
      }
    >
      {(t) => <Waterfall trace={t} />}
    </Panel>
    </div>
  );
}

function Waterfall({ trace }: { trace: Detail }) {
  const d = useDashboard();
  const rows = buildTree(trace.spans);
  const [selected, setSelected] = useState<Span | null>(null);
  const requestIds = [...new Set(trace.spans.map((s) => s.requestId).filter((r): r is string => r !== null))];
  const span = trace.durationUs || 1;
  return (
    <div className="waterfall-wrap">
      <dl className="trace-facts">
        <div>
          <dt>Duration</dt>
          <dd>{formatDurationUs(trace.durationUs)}</dd>
        </div>
        <div>
          <dt>Spans</dt>
          <dd>{trace.spans.length}</dd>
        </div>
        <div>
          <dt>Service path</dt>
          <dd data-testid="service-path">{servicePath(trace.spans).join(', ') || trace.services.join(', ')}</dd>
        </div>
        <div>
          <dt>Request ID</dt>
          <dd className="mono" data-testid="request-ids">{requestIds.join(', ') || '–'}</dd>
        </div>
        <div>
          <dt>Errors</dt>
          <dd>{trace.spans.filter((s) => s.error).length}</dd>
        </div>
      </dl>
      {trace.warnings.length > 0 ? (
        <ul className="warnings" aria-label="Trace warnings">
          {trace.warnings.map((w) => (
            <li key={w}>{w}</li>
          ))}
        </ul>
      ) : null}
      <div className="table-scroll">
        <table className="data-table waterfall" data-testid="waterfall">
          <caption className="sr-only">Span hierarchy with timing</caption>
          <thead>
            <tr>
              <th scope="col">Span</th>
              <th scope="col">Service</th>
              <th scope="col">Kind</th>
              <th scope="col" className="timeline-col">
                Timeline
              </th>
              <th scope="col">Duration</th>
              <th scope="col">Status</th>
            </tr>
          </thead>
          <tbody>
            {rows.map(({ span: s, depth, orphan }) => {
              const left = ((s.startUs - trace.startUs) / span) * 100;
              const width = Math.max(0.5, (s.durationUs / span) * 100);
              return (
                <tr
                  key={s.spanId}
                  data-span-id={s.spanId}
                  data-depth={depth}
                  data-service={s.service}
                  data-error={s.error}
                  className={`${d.highlight === s.service ? 'is-highlighted' : ''} ${selected?.spanId === s.spanId ? 'is-selected' : ''}`}
                >
                  <th scope="row">
                    <span className="indent" style={{ paddingLeft: `${depth * 16}px` }}>
                      <button
                        type="button"
                        className="link-button"
                        aria-pressed={selected?.spanId === s.spanId}
                        onClick={() => setSelected(selected?.spanId === s.spanId ? null : s)}
                      >
                        {s.name}
                      </button>
                      {orphan ? <span className="badge badge-muted">parent missing</span> : null}
                    </span>
                  </th>
                  <td>{s.service}</td>
                  <td>{s.kind}</td>
                  <td className="timeline-col">
                    <svg viewBox="0 0 100 10" preserveAspectRatio="none" className="bar" aria-hidden="true">
                      <rect x={left} y={1} width={width} height={8} fill={serviceColor(s.service, d.services)} />
                    </svg>
                  </td>
                  <td className="num">{formatDurationUs(s.durationUs)}</td>
                  <td>
                    <StatusBadge error={s.error} httpStatus={s.httpStatus} />
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      {selected ? (
        <section className="span-details" aria-label={`Attributes of span ${selected.name}`} data-testid="span-details">
          <h3>
            {selected.service}: {selected.name}
          </h3>
          {selected.statusMessage ? <p className="field-error">Status: {selected.statusMessage}</p> : null}
          <dl className="attributes">
            <div>
              <dt>span ID</dt>
              <dd className="mono">{selected.spanId}</dd>
            </div>
            <div>
              <dt>parent span ID</dt>
              <dd className="mono">{selected.parentSpanId ?? '– (root)'}</dd>
            </div>
            {Object.entries(selected.attributes).map(([k, v]) => (
              <div key={k}>
                <dt>{k}</dt>
                <dd className="mono">{v}</dd>
              </div>
            ))}
          </dl>
        </section>
      ) : null}
    </div>
  );
}
