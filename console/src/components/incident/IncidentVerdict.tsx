import type { Finding, IncidentAnalysis } from '../../api/types';
import { serviceColor } from '../../lib/colors';
import { formatMs, formatPercent } from '../../lib/format';
import { useDashboard } from '../../state/dashboard';

function ServiceName({ name }: { name: string }) {
  const d = useDashboard();
  return (
    <strong
      className="verdict-service"
      style={{ background: serviceColor(name, d.services) }}
      onMouseEnter={() => d.setHighlight(name)}
      onMouseLeave={() => d.setHighlight(null)}
    >
      {name}
    </strong>
  );
}

function Change({ f }: { f: Finding }) {
  const fmt = f.measure === 'selfMsPerTrace' ? formatMs : formatPercent;
  const unit = f.measure === 'selfMsPerTrace' ? 'per request' : 'of requests';
  return (
    <span className="verdict-change">
      {fmt(f.baseline)} <span aria-label="then">→</span> <b>{fmt(f.fault)}</b> <span aria-label="then">→</span>{' '}
      {f.after === null ? 'pending' : fmt(f.after)} <span className="muted-inline">{unit}</span>
    </span>
  );
}

export function Verdict({ a }: { a: IncidentAnalysis }) {
  const lat = a.latencySource;
  const op = a.operationSource?.service === lat?.service ? a.operationSource : null;
  const err = a.errorSource;
  const found = [lat?.service, err?.service].filter((s): s is string => Boolean(s));
  const truth = a.injectedService;
  return (
    <div className="verdict" data-testid="incident-verdict">
      {lat ? (
        <p data-testid="verdict-latency" data-service={lat.service}>
          <span className="verdict-kicker">Time went into</span> <ServiceName name={lat.service} />
          {op?.operation ? <code className="verdict-op">{op.operation}</code> : null}
          <Change f={lat} />
        </p>
      ) : (
        <p data-testid="verdict-latency" data-service="">
          <span className="verdict-kicker">Latency</span> unchanged beyond noise
        </p>
      )}
      {err ? (
        <p data-testid="verdict-errors" data-service={err.service}>
          <span className="verdict-kicker">Errors began in</span> <ServiceName name={err.service} />
          {err.operation ? (
            <code className="verdict-op">
              {err.operation}
              {err.callee ? ` → ${err.callee}` : ''}
            </code>
          ) : null}
          <Change f={err} />
        </p>
      ) : (
        <p data-testid="verdict-errors" data-service="">
          <span className="verdict-kicker">Errors</span> none new
        </p>
      )}
      <p className="verdict-truth" data-testid="verdict-truth">
        Injected in <strong>{truth ?? 'unknown'}</strong>{' '}
        {truth && found.length > 0 ? (
          found.includes(truth) ? (
            <span className="badge badge-ok">localised ✓</span>
          ) : (
            <span className="badge badge-error">localised elsewhere ✗</span>
          )
        ) : null}
      </p>
    </div>
  );
}
