import type { PhaseView } from '../../api/types';
import { serviceColor } from '../../lib/colors';
import { formatMs } from '../../lib/format';
import { factor, phase } from '../../lib/incident';
import { useDashboard } from '../../state/dashboard';

export function OperationsTable({ phases }: { phases: PhaseView[] }) {
  const d = useDashboard();
  const keys = new Map<string, { service: string; operation: string }>();
  for (const p of phases) for (const o of p.operations) keys.set(`${o.service} ${o.operation}`, o);
  const get = (name: 'baseline' | 'fault' | 'after', k: string) =>
    phase(phases, name)?.operations.find((o) => `${o.service} ${o.operation}` === k);
  const rows = [...keys.entries()]
    .map(([k, o]) => ({
      k,
      ...o,
      b: get('baseline', k),
      f: get('fault', k),
      a: get('after', k),
    }))
    .sort((x, y) => (y.f?.selfMsPerTrace ?? 0) - (x.f?.selfMsPerTrace ?? 0))
    .slice(0, 8);
  if (rows.length === 0) return null;
  return (
    <div className="table-scroll">
      <table className="data-table" data-testid="incident-operations">
        <caption className="chart-title caption-left">Operations by self time per request</caption>
        <thead>
          <tr>
            <th scope="col">Operation</th>
            <th scope="col" className="num">
              Before
            </th>
            <th scope="col" className="num">
              During
            </th>
            <th scope="col" className="num">
              After
            </th>
            <th scope="col" className="num">
              Calls / request
            </th>
          </tr>
        </thead>
        <tbody>
          {rows.map((r) => {
            const callsBefore = r.b?.callsPerTrace ?? null;
            const callsDuring = r.f?.callsPerTrace ?? null;
            const callsChanged =
              callsDuring !== null && (callsBefore === null || callsDuring >= callsBefore * 1.5 + 0.5);
            return (
              <tr
                key={r.k}
                className={d.highlight === r.service ? 'is-highlighted' : ''}
                onMouseEnter={() => d.setHighlight(r.service)}
                onMouseLeave={() => d.setHighlight(null)}
              >
                <th scope="row">
                  <span
                    className="swatch"
                    style={{ background: serviceColor(r.service, d.services) }}
                    aria-hidden="true"
                  />{' '}
                  {r.service} <code>{r.operation}</code>
                </th>
                <td className="num">{formatMs(r.b?.selfMsPerTrace ?? null)}</td>
                <td className="num">
                  <b>{formatMs(r.f?.selfMsPerTrace ?? null)}</b>{' '}
                  <span className="factor">{factor(r.b?.selfMsPerTrace ?? null, r.f?.selfMsPerTrace ?? null)}</span>
                </td>
                <td className="num">{formatMs(r.a?.selfMsPerTrace ?? null)}</td>
                <td className={`num ${callsChanged ? 'calls-changed' : ''}`}>
                  {callsBefore === null ? '–' : callsBefore.toFixed(1)}
                  {callsChanged && callsDuring !== null ? ` → ${callsDuring.toFixed(1)}` : ''}
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
