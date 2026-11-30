import { scaleLinear, scaleLog } from 'd3-scale';
import type { PhaseView, ServicePhase } from '../../api/types';
import { useElementWidth } from '../../hooks/useElementWidth';
import { serviceColor } from '../../lib/colors';
import { formatMs } from '../../lib/format';
import { PHASES, dodge, phase, servicePhase } from '../../lib/incident';
import { useDashboard } from '../../state/dashboard';

interface SlopeProps {
  title: string;
  testId: string;
  phases: PhaseView[];
  services: string[];
  value: (s: ServicePhase | undefined) => number | null;
  format: (v: number | null) => string;
  log?: boolean;
}

const SM = { top: 14, right: 124, bottom: 22, left: 12 };

/** Before → during → after per service; the slope is the change. */
export function SlopeChart({ title, testId, phases, services, value, format, log = false }: SlopeProps) {
  const d = useDashboard();
  const [ref, width] = useElementWidth<HTMLDivElement>(320);
  const height = 190;
  const innerW = Math.max(120, width - SM.left - SM.right);
  const innerH = height - SM.top - SM.bottom;
  const rows = services.map((s) => ({
    service: s,
    values: PHASES.map((p) => value(servicePhase(phase(phases, p.name), s))),
  }));
  const all = rows.flatMap((r) => r.values).filter((v): v is number => v !== null);
  const max = Math.max(...all, log ? 1 : 0.05);
  const y = log
    ? scaleLog()
        .domain([Math.max(0.1, Math.min(...all, max) * 0.8), max * 1.2])
        .range([innerH, 0])
        .clamp(true)
    : scaleLinear()
        .domain([0, max * 1.1])
        .range([innerH, 0]);
  const x = (i: number) => (innerW * i) / (PHASES.length - 1);
  const points = (values: (number | null)[]) =>
    values.map((v, i) => (v === null ? null : ([x(i), y(Math.max(v, log ? 0.1 : 0))] as const)));
  const peakY = dodge(
    rows.flatMap((r) => {
      const p = points(r.values)[1];
      return p ? [{ key: r.service, y: p[1] }] : [];
    }),
    13,
    innerH,
  );
  const lastY = dodge(
    rows.flatMap((r) => {
      const p = [...points(r.values)].reverse().find((q) => q !== null);
      return p ? [{ key: r.service, y: p[1] }] : [];
    }),
    13,
    innerH,
  );
  return (
    <figure className="chart slope" data-testid={testId}>
      <figcaption className="chart-title">{title}</figcaption>
      <div ref={ref}>
        <svg
          className="slope-svg"
          width={width}
          height={height}
          role="img"
          aria-label={`${title}: before, during and after`}
        >
          <g transform={`translate(${SM.left},${SM.top})`}>
            {PHASES.map((p, i) => (
              <g key={p.name}>
                <line
                  x1={x(i)}
                  x2={x(i)}
                  y1={0}
                  y2={innerH}
                  className={`slope-axis ${p.name === 'fault' ? 'is-fault' : ''}`}
                />
                <text x={x(i)} y={innerH + 16} textAnchor="middle" className="tick">
                  {p.label}
                </text>
              </g>
            ))}
            {rows.map((r) => {
              const pts = points(r.values);
              const dPath = pts
                .map((p, i) => (p === null ? '' : `${i === 0 || pts[i - 1] === null ? 'M' : 'L'}${p[0]},${p[1]}`))
                .join('');
              const color = serviceColor(r.service, d.services);
              const dim = d.highlight !== null && d.highlight !== r.service;
              const last = [...pts].reverse().find((p) => p !== null);
              const lastValue = [...r.values].reverse().find((v) => v !== null) ?? null;
              const peak = r.values[1] ?? null;
              const peakPt = pts[1];
              return (
                <g
                  key={r.service}
                  data-testid={`${testId}-${r.service}`}
                  data-values={r.values.map((v) => (v === null ? '' : v.toFixed(4))).join(',')}
                  data-highlighted={d.highlight === r.service}
                  opacity={dim ? 0.25 : 1}
                  onMouseEnter={() => d.setHighlight(r.service)}
                  onMouseLeave={() => d.setHighlight(null)}
                >
                  <path d={dPath} fill="none" stroke={color} strokeWidth={d.highlight === r.service ? 3.5 : 2.25} />
                  {pts.map((p, i) => (p === null ? null : <circle key={i} cx={p[0]} cy={p[1]} r={3.5} fill={color} />))}
                  {peakPt && peak !== null ? (
                    <text x={peakPt[0] + 6} y={(peakY.get(r.service) ?? peakPt[1]) - 4} className="slope-label">
                      {r.service} {format(peak)}
                    </text>
                  ) : null}
                  {last ? (
                    <g transform={`translate(${innerW + 8},${lastY.get(r.service) ?? last[1]})`}>
                      <line x1={0} x2={10} y1={0} y2={0} stroke={color} strokeWidth={3} />
                      <text x={14} y={4} className="slope-label">
                        {r.service} {format(lastValue)}
                      </text>
                    </g>
                  ) : null}
                </g>
              );
            })}
          </g>
        </svg>
      </div>
      <table className="sr-only">
        <caption>{title}</caption>
        <thead>
          <tr>
            <th scope="col">Service</th>
            {PHASES.map((p) => (
              <th key={p.name} scope="col">
                {p.label}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => (
            <tr key={r.service}>
              <th scope="row">{r.service}</th>
              {r.values.map((v, i) => (
                <td key={i}>{format(v)}</td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </figure>
  );
}

/** Where each phase's request time went: self time per service, as a share of the whole request. */
export function TimeBars({ phases, services }: { phases: PhaseView[]; services: string[] }) {
  const d = useDashboard();
  return (
    <figure className="chart time-bars" data-testid="time-bars">
      <figcaption className="chart-title">Where request time went</figcaption>
      {PHASES.map((p) => {
        const view = phase(phases, p.name);
        const total = view?.services.reduce((acc, s) => acc + (s.selfMsPerTrace ?? 0), 0) ?? 0;
        return (
          <div key={p.name} className="time-row" data-testid={`timebar-${p.name}`}>
            <div className="time-row-head">
              <span>{p.label}</span>
              <span className="legend-value">{view && view.sampledTraces > 0 ? formatMs(total) : '–'}</span>
            </div>
            <div className="time-bar" role="img" aria-label={`${p.label}: ${describeShares(view, services)}`}>
              {view && view.sampledTraces > 0
                ? services.map((s) => {
                    const share = servicePhase(view, s)?.shareOfTime ?? 0;
                    if (share <= 0) return null;
                    return (
                      <span
                        key={s}
                        className={`time-seg ${d.highlight === s ? 'is-highlighted-seg' : ''}`}
                        data-service={s}
                        data-share={share.toFixed(4)}
                        style={{
                          width: `${share * 100}%`,
                          background: serviceColor(s, d.services),
                        }}
                        onMouseEnter={() => d.setHighlight(s)}
                        onMouseLeave={() => d.setHighlight(null)}
                      >
                        {share >= 0.08 ? (
                          <span className="seg-label">
                            {share >= 0.3 ? `${s} ${Math.round(share * 100)}%` : `${Math.round(share * 100)}%`}
                          </span>
                        ) : null}
                      </span>
                    );
                  })
                : null}
            </div>
          </div>
        );
      })}
      <p className="panel-subtitle">Self time per request, from sampled traces</p>
    </figure>
  );
}

function describeShares(view: PhaseView | undefined, services: string[]): string {
  if (!view || view.sampledTraces === 0) return 'no traces';
  return services.map((s) => `${s} ${Math.round((servicePhase(view, s)?.shareOfTime ?? 0) * 100)} %`).join(', ');
}
