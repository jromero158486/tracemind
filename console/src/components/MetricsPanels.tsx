import { useState } from 'react';
import type { Metrics } from '../api/types';
import { DEMO_MODE } from '../api/mode';
import { QUANTILE_DASH, serviceColor } from '../lib/colors';
import { formatMs, formatPercent, formatRate } from '../lib/format';
import { useDashboard } from '../state/dashboard';
import { LineChart, type ChartSeries } from './LineChart';

export function TrafficCharts({ metrics }: { metrics: Metrics }) {
  const d = useDashboard();
  const services = Object.keys(metrics.services);
  const domain: [number, number] = [metrics.window.start, metrics.window.end];
  const stepMs = metrics.stepSeconds * 1000;
  const series = (key: 'requestRate' | 'errorRatio'): ChartSeries[] =>
    services.map((s) => ({
      key: `${s}-${key}`,
      label: s,
      service: s,
      color: serviceColor(s, d.services),
      points: metrics.services[s]?.[key] ?? [],
    }));
  return (
    <div className="chart-grid two">
      <LineChart
        title="Request rate (server spans per second)"
        series={series('requestRate')}
        domain={domain}
        stepMs={stepMs}
        format={formatRate}
        testId="chart-request-rate"
      />
      <LineChart
        title="Error rate (share of server spans with status ERROR)"
        series={series('errorRatio')}
        domain={domain}
        stepMs={stepMs}
        format={formatPercent}
        testId="chart-error-rate"
      />
    </div>
  );
}

export function LatencyCharts({ metrics }: { metrics: Metrics }) {
  const d = useDashboard();
  const domain: [number, number] = [metrics.window.start, metrics.window.end];
  const stepMs = metrics.stepSeconds * 1000;
  return (
    <div className="chart-grid">
      {Object.entries(metrics.services).map(([service, m]) => {
        const color = serviceColor(service, d.services);
        const series: ChartSeries[] = (['p50', 'p95', 'p99'] as const).map((q) => ({
          key: `${service}-${q}`,
          label: q,
          service,
          color,
          dash: QUANTILE_DASH[q],
          points: m[q],
        }));
        return (
          <div
            key={service}
            className={`latency-cell ${d.highlight === service ? 'is-highlighted' : ''}`}
            data-testid={`latency-${service}`}
          >
            <LineChart
              title={`${service} — server span latency p50 / p95 / p99`}
              series={series}
              domain={domain}
              stepMs={stepMs}
              format={formatMs}
              height={150}
            />
          </div>
        );
      })}
    </div>
  );
}

export function QueryDetails({ metrics }: { metrics: Metrics }) {
  const [open, setOpen] = useState(false);
  return (
    <div className="query-details">
      <button type="button" className="link-button" aria-expanded={open} onClick={() => setOpen((v) => !v)}>
        {open ? 'Hide' : 'Show'} {DEMO_MODE ? 'data details' : `PromQL (${metrics.stepSeconds} s step, ${metrics.rateWindow} rate window)`}
      </button>
      {open ? (
        <dl>
          {Object.entries(metrics.queries).map(([k, q]) => (
            <div key={k}>
              <dt>{k}</dt>
              <dd>
                <code>{q}</code>
              </dd>
            </div>
          ))}
        </dl>
      ) : null}
    </div>
  );
}
