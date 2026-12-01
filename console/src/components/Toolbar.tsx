import { useId, useState, type FormEvent } from 'react';
import { DEMO_MODE, DEMO_NOW } from '../api/mode';
import { serviceColor } from '../lib/colors';
import { PRESETS, fromLocalInput, resolveRange, toLocalInput, validateRange, type PresetId } from '../lib/time';
import { useDashboard } from '../state/dashboard';

export function Toolbar({ onRefresh }: { onRefresh: () => void }) {
  const d = useDashboard();
  const selectId = useId();
  const [custom, setCustom] = useState<{ start: string; end: string } | null>(null);
  const [rangeError, setRangeError] = useState<string | null>(null);
  const value = d.selection.kind === 'relative' ? d.selection.preset : 'custom';

  const onSelect = (next: string) => {
    if (next === 'custom') {
      const r = resolveRange(d.selection, DEMO_MODE ? DEMO_NOW : Date.now());
      setCustom({ start: toLocalInput(r.start), end: toLocalInput(r.end) });
      setRangeError(null);
      return;
    }
    setCustom(null);
    setRangeError(null);
    d.setSelection({ kind: 'relative', preset: next as PresetId });
  };

  const applyCustom = (e: FormEvent) => {
    e.preventDefault();
    if (!custom) return;
    const start = fromLocalInput(custom.start);
    const end = fromLocalInput(custom.end);
    const problem = validateRange(start, end, DEMO_MODE ? DEMO_NOW : Date.now());
    setRangeError(problem);
    if (!problem) {
      d.setSelection({ kind: 'absolute', start, end });
      d.setLive(false);
    }
  };

  return (
    <div className="toolbar" role="group" aria-label="Dashboard controls">
      <div className="control">
        <label htmlFor={selectId}>Time range</label>
        <select id={selectId} value={custom ? 'custom' : value} onChange={(e) => onSelect(e.target.value)}>
          {PRESETS.map((p) => (
            <option key={p.id} value={p.id}>
              {p.label}
            </option>
          ))}
          <option value="custom">Custom range…</option>
        </select>
      </div>
      {custom ? (
        <form className="control custom-range" onSubmit={applyCustom} aria-label="Custom time range">
          <label>
            From
            <input
              type="datetime-local"
              value={custom.start}
              onChange={(e) => setCustom({ ...custom, start: e.target.value })}
              required
            />
          </label>
          <label>
            To
            <input
              type="datetime-local"
              value={custom.end}
              onChange={(e) => setCustom({ ...custom, end: e.target.value })}
              required
            />
          </label>
          <button type="submit">Apply</button>
          {rangeError ? (
            <span className="field-error" role="alert">
              {rangeError}
            </span>
          ) : null}
        </form>
      ) : null}
      {DEMO_MODE ? null : <div className="control">
        <label className="checkbox">
          <input
            type="checkbox"
            checked={d.live}
            disabled={d.selection.kind === 'absolute'}
            onChange={(e) => d.setLive(e.target.checked)}
          />
          Auto-refresh every 10 s
        </label>
      </div>}
      <button type="button" onClick={onRefresh}>
        {DEMO_MODE ? 'Refresh view' : 'Refresh now'}
      </button>
      <ServiceFilter />
    </div>
  );
}

function ServiceFilter() {
  const d = useDashboard();
  if (d.services.length === 0) return null;
  return (
    <fieldset className="control service-filter">
      <legend>Services</legend>
      <label className="checkbox">
        <input type="checkbox" checked={d.selected.length === 0} onChange={() => d.setSelected([])} />
        All
      </label>
      {d.services.map((s) => (
        <label
          key={s}
          className={`checkbox chip ${d.highlight === s ? 'is-highlighted' : ''}`}
          onMouseEnter={() => d.setHighlight(s)}
          onMouseLeave={() => d.setHighlight(null)}
        >
          <input type="checkbox" checked={d.selected.includes(s)} onChange={() => d.toggleService(s)} />
          <span className="swatch" aria-hidden="true" style={{ background: serviceColor(s, d.services) }} />
          {s}
        </label>
      ))}
    </fieldset>
  );
}
