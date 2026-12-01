import type { Polled } from '../hooks/usePolled';
import type { Status } from '../api/types';
import { DEMO_MODE } from '../api/mode';
import { formatClock } from '../lib/format';
import { errorText } from './Panel';

export function StatusBar({ status }: { status: Polled<Status> }) {
  if (DEMO_MODE) return <div className="status-bar" role="status">Example data · no live backend</div>;
  const s = status.data;
  const targets = s ? Object.values(s.scrapeTargets) : [];
  const up = targets.filter((t) => t === 'up').length;
  return (
    <div className="status-bar" role="status" aria-live="polite" data-testid="status-bar">
      {s ? (
        <>
          <Indicator label="Jaeger" ok={s.jaeger.up} detail={s.jaeger.detail} />
          <Indicator label="Prometheus" ok={s.prometheus.up} detail={s.prometheus.detail} />
          <span className={`indicator ${up === targets.length && targets.length > 0 ? 'ok' : 'bad'}`}>
            Scrape targets {up}/{targets.length} up
          </span>
          <span className="indicator-time">checked {formatClock(s.checkedAt)}</span>
        </>
      ) : status.error ? (
        <span className="indicator bad">Console API unreachable: {errorText(status.error)}</span>
      ) : (
        <span className="muted">Checking backends…</span>
      )}
    </div>
  );
}

function Indicator({ label, ok, detail }: { label: string; ok: boolean; detail: string }) {
  return (
    <span className={`indicator ${ok ? 'ok' : 'bad'}`} title={detail}>
      {ok ? null : <span aria-hidden="true">▲</span>} {label} {ok ? 'up' : 'down'}
    </span>
  );
}
