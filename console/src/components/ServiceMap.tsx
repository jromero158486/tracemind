import { useState, type KeyboardEvent } from 'react';
import type { Topology } from '../api/types';
import { serviceColor } from '../lib/colors';
import { formatMs } from '../lib/format';
import { NODE_H, NODE_W, layeredLayout } from '../lib/graphLayout';
import { isVisible, useDashboard } from '../state/dashboard';

/** Service dependency map derived from parent/child span links in the sampled traces. */
export function ServiceMap({ topology }: { topology: Topology }) {
  const d = useDashboard();
  const [showTable, setShowTable] = useState(false);
  const ids = topology.nodes.map((n) => n.service);
  const layout = layeredLayout(ids, topology.edges);
  const maxCalls = Math.max(1, ...topology.edges.map((e) => e.calls));
  const related = (service: string) =>
    d.highlight === service ||
    topology.edges.some(
      (e) => (e.source === d.highlight && e.target === service) || (e.target === d.highlight && e.source === service),
    );
  const dimmed = (service: string) =>
    (d.highlight !== null && !related(service)) || (d.highlight === null && !isVisible(service, d.selected));

  const onKey = (e: KeyboardEvent, service: string) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      d.toggleService(service);
    }
  };

  return (
    <div className="service-map">
      <svg
        viewBox={`0 0 ${layout.width} ${layout.height}`}
        role="group"
        aria-label={`Service map with ${topology.nodes.length} services and ${topology.edges.length} dependencies`}
        className="map-svg"
        data-testid="service-map"
      >
        <defs>
          <marker id="arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="10" markerHeight="10" markerUnits="userSpaceOnUse" orient="auto">
            <path d="M0,0 L10,5 L0,10 z" className="edge-arrow" />
          </marker>
        </defs>
        {topology.edges.map((e) => {
          const a = layout.nodes.get(e.source);
          const b = layout.nodes.get(e.target);
          if (!a || !b) return null;
          const x1 = a.x + NODE_W;
          const y1 = a.y + NODE_H / 2;
          const x2 = b.x - 2;
          const y2 = b.y + NODE_H / 2;
          const skip = b.layer - a.layer > 1;
          const midX = (x1 + x2) / 2;
          const bend = skip ? Math.max(a.y, b.y) + NODE_H + 40 : (y1 + y2) / 2;
          const path = skip
            ? `M${x1},${y1} C${midX},${bend} ${midX},${bend} ${x2},${y2}`
            : `M${x1},${y1} C${midX},${y1} ${midX},${y2} ${x2},${y2}`;
          const active = d.highlight === null || d.highlight === e.source || d.highlight === e.target;
          const width = 1.5 + (4.5 * e.calls) / maxCalls;
          const labelY = skip ? bend - 6 : (y1 + y2) / 2 - 22;
          return (
            <g
              key={`${e.source}-${e.target}`}
              className={`edge ${e.errors > 0 ? 'has-errors' : ''}`}
              opacity={active ? 1 : 0.2}
              data-testid={`edge-${e.source}-${e.target}`}
            >
              <title>{`${e.source} → ${e.target}: ${e.calls} calls, ${e.errors} with errors, p50 ${formatMs(e.p50Ms)}, p95 ${formatMs(e.p95Ms)}`}</title>
              <path
                d={path}
                fill="none"
                className={`edge-path ${e.errors > 0 ? 'is-error' : ''}`}
                strokeWidth={width}
                strokeDasharray={e.errors > 0 ? '7 4' : undefined}
                markerEnd="url(#arrow)"
              />
              <text x={midX} y={labelY} textAnchor="middle" className="edge-label">
                <tspan x={midX}>
                  {e.calls} calls · p95 {formatMs(e.p95Ms)}
                </tspan>
                {e.errors > 0 ? (
                  <tspan x={midX} dy="13" className="edge-error">
                    ▲ {e.errors} with errors
                  </tspan>
                ) : null}
              </text>
            </g>
          );
        })}
        {topology.nodes.map((n) => {
          const p = layout.nodes.get(n.service);
          if (!p) return null;
          const selected = d.selected.includes(n.service);
          return (
            <g
              key={n.service}
              transform={`translate(${p.x},${p.y})`}
              className={`node ${d.highlight === n.service ? 'is-highlighted' : ''}`}
              opacity={dimmed(n.service) ? 0.35 : 1}
              role="button"
              tabIndex={0}
              aria-pressed={selected}
              aria-label={`${n.service}: ${n.serverSpans} server spans, ${n.serverErrors} errors, p95 ${formatMs(n.p95Ms)}. ${selected ? 'Remove from' : 'Add to'} service filter.`}
              data-testid={`node-${n.service}`}
              data-highlighted={d.highlight === n.service}
              onMouseEnter={() => d.setHighlight(n.service)}
              onMouseLeave={() => d.setHighlight(null)}
              onFocus={() => d.setHighlight(n.service)}
              onBlur={() => d.setHighlight(null)}
              onClick={() => d.toggleService(n.service)}
              onKeyDown={(e) => onKey(e, n.service)}
            >
              <rect
                width={NODE_W}
                height={NODE_H}
                rx={8}
                className={`node-box ${selected || d.highlight === n.service ? 'is-on' : ''}`}
              />
              <rect width={4} height={NODE_H} fill={serviceColor(n.service, ids)} />
              <text x={18} y={24} className="node-title">
                {n.service}
              </text>
              <text x={18} y={44} className="node-meta">
                {n.serverSpans} req · p95 {formatMs(n.p95Ms)}
              </text>
              {n.serverErrors > 0 ? (
                <text x={NODE_W - 10} y={24} textAnchor="end" className="node-error">
                  ▲ {n.serverErrors}
                </text>
              ) : null}
            </g>
          );
        })}
      </svg>
      <div className="map-foot">
      <p className="muted small">
        Derived from {topology.sampledTraces} sampled traces (up to {topology.tracesPerServiceLimit} per service).
        {topology.truncated ? ' The per-service limit was reached, so counts are a sample, not totals.' : ''} Click a
        service to filter; edge width ∝ calls; dashed red edges had error spans.
      </p>
      <button type="button" className="link-button" onClick={() => setShowTable((v) => !v)} aria-expanded={showTable}>
        {showTable ? 'Hide' : 'Show'} dependency table
      </button>
      </div>
      {showTable ? (
        <table className="data-table">
          <caption className="sr-only">Service dependencies</caption>
          <thead>
            <tr>
              <th scope="col">Caller → callee</th>
              <th scope="col">Calls</th>
              <th scope="col">Error calls</th>
              <th scope="col">p50</th>
              <th scope="col">p95</th>
            </tr>
          </thead>
          <tbody>
            {topology.edges.map((e) => (
              <tr key={`${e.source}-${e.target}`}>
                <th scope="row">
                  {e.source} → {e.target}
                </th>
                <td>{e.calls}</td>
                <td>{e.errors}</td>
                <td>{formatMs(e.p50Ms)}</td>
                <td>{formatMs(e.p95Ms)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : null}
    </div>
  );
}
