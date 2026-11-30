import { scaleLinear, scaleTime } from 'd3-scale';
import { line } from 'd3-shape';
import { useId, useState, type MouseEvent } from 'react';
import type { Point } from '../api/types';
import { formatClock } from '../lib/format';
import { maxValue, valueAt, withGaps } from '../lib/series';
import { useElementWidth } from '../hooks/useElementWidth';
import { useDashboard } from '../state/dashboard';

export interface ChartSeries {
  key: string;
  label: string;
  service: string;
  color: string;
  dash?: string | undefined;
  points: Point[];
}

interface Props {
  title: string;
  series: ChartSeries[];
  domain: [number, number];
  stepMs: number;
  format: (v: number | null) => string;
  height?: number;
  testId?: string;
}

const M = { top: 10, right: 12, bottom: 24, left: 58 };

/** SVG line chart sharing hover time and service highlighting with every other chart; has a table fallback. */
export function LineChart({ title, series, domain, stepMs, format, height = 170, testId }: Props) {
  const d = useDashboard();
  const [ref, width] = useElementWidth<HTMLDivElement>();
  const [showTable, setShowTable] = useState(false);
  const descId = useId();
  const innerW = Math.max(80, width - M.left - M.right);
  const innerH = height - M.top - M.bottom;
  const x = scaleTime().domain(domain).range([0, innerW]);
  const top = maxValue(series.map((s) => s.points));
  const y = scaleLinear()
    .domain([0, top > 0 ? top * 1.1 : 1])
    .range([innerH, 0])
    .nice(4);
  const path = line<Point>()
    .defined((p) => p.v !== null)
    .x((p) => x(p.t))
    .y((p) => y(p.v ?? 0));

  const onMove = (e: MouseEvent<SVGRectElement>) => {
    const box = e.currentTarget.getBoundingClientRect();
    const t = x.invert(((e.clientX - box.left) / box.width) * innerW).getTime();
    d.setHoverTime(Math.round(t / stepMs) * stepMs);
  };
  const hover = d.hoverTime !== null && d.hoverTime >= domain[0] && d.hoverTime <= domain[1] ? d.hoverTime : null;
  const times = [...new Set(series.flatMap((s) => s.points.map((p) => p.t)))].sort((a, b) => a - b);

  return (
    <figure className="chart" data-testid={testId}>
      <figcaption className="chart-title">{title}</figcaption>
      <div ref={ref} className="chart-body">
        <svg width={width} height={height} role="img" aria-labelledby={descId}>
          <desc id={descId}>
            {`${title}. ${series.map((s) => `${s.label}: latest ${format(lastDefined(s.points))}`).join('; ')}. Use the table toggle for exact values.`}
          </desc>
          <g transform={`translate(${M.left},${M.top})`}>
            {y.ticks(4).map((v) => (
              <g key={v} transform={`translate(0,${y(v)})`}>
                <line x2={innerW} className="grid-line" />
                <text x={-6} dy="0.32em" textAnchor="end" className="tick">
                  {format(v)}
                </text>
              </g>
            ))}
            {x.ticks(Math.max(2, Math.floor(innerW / 110))).map((t) => (
              <text key={t.getTime()} x={x(t)} y={innerH + 16} textAnchor="middle" className="tick">
                {formatClock(t.getTime())}
              </text>
            ))}
            {series.map((s) => {
              const faded = d.highlight !== null && d.highlight !== s.service;
              return (
                <path
                  key={s.key}
                  d={path(withGaps(s.points, stepMs)) ?? undefined}
                  fill="none"
                  stroke={s.color}
                  strokeWidth={d.highlight === s.service ? 3 : 2}
                  strokeDasharray={s.dash}
                  opacity={faded ? 0.2 : 1}
                  data-series={s.key}
                  data-highlighted={d.highlight === s.service}
                />
              );
            })}
            {hover !== null ? <line x1={x(hover)} x2={x(hover)} y2={innerH} className="hover-line" strokeDasharray="3 3" /> : null}
            <rect
              width={innerW}
              height={innerH}
              fill="transparent"
              onMouseMove={onMove}
              onMouseLeave={() => d.setHoverTime(null)}
            />
          </g>
        </svg>
      </div>
      <ul className="legend">
        {series.map((s) => (
          <li key={s.key}>
            <button
              type="button"
              className={`legend-item ${d.highlight === s.service ? 'is-highlighted' : ''}`}
              onMouseEnter={() => d.setHighlight(s.service)}
              onMouseLeave={() => d.setHighlight(null)}
              onFocus={() => d.setHighlight(s.service)}
              onBlur={() => d.setHighlight(null)}
            >
              <svg width="22" height="8" aria-hidden="true">
                <line x1="0" x2="22" y1="4" y2="4" stroke={s.color} strokeWidth="2.5" strokeDasharray={s.dash} />
              </svg>
              {s.label}:{' '}
              <span className="legend-value">
                {format(hover !== null ? valueAt(s.points, hover, stepMs) : lastDefined(s.points))}
              </span>
              <span className="sr-only">{hover !== null ? ` at ${formatClock(hover)}` : ' (latest)'}</span>
            </button>
          </li>
        ))}
        {hover !== null ? <li className="muted small">at {formatClock(hover)}</li> : null}
      </ul>
      <button type="button" className="link-button" aria-expanded={showTable} onClick={() => setShowTable((v) => !v)}>
        {showTable ? 'Hide' : 'Show'} data table
      </button>
      {showTable ? (
        <div className="table-scroll">
          <table className="data-table">
            <caption className="sr-only">{title}</caption>
            <thead>
              <tr>
                <th scope="col">Time</th>
                {series.map((s) => (
                  <th scope="col" key={s.key}>
                    {s.label}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {times.map((t) => (
                <tr key={t}>
                  <th scope="row">{formatClock(t)}</th>
                  {series.map((s) => (
                    <td key={s.key}>{format(valueAt(s.points, t, stepMs / 2))}</td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : null}
    </figure>
  );
}

function lastDefined(points: Point[]): number | null {
  for (let i = points.length - 1; i >= 0; i--) {
    const v = points[i]?.v;
    if (v !== null && v !== undefined) return v;
  }
  return null;
}
