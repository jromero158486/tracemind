import { useCallback, useState } from 'react';
import { api } from '../api/client';
import type { Episode, IncidentAnalysis, IncidentList, PhaseView } from '../api/types';
import { usePolled } from '../hooks/usePolled';
import { formatClock, formatMs, formatPercent, shortId } from '../lib/format';
import { episodeKey, orderServices, phase, phaseProgress, recovery, servicePhase } from '../lib/incident';
import { useDashboard } from '../state/dashboard';
import { errorText } from './Panel';
import { EpisodeStrip } from './incident/EpisodeStrip';
import { SlopeChart, TimeBars } from './incident/IncidentCharts';
import { OperationsTable } from './incident/IncidentOperations';
import { Verdict } from './incident/IncidentVerdict';

const POLL_MS = 5_000;

export function IncidentView({ list }: { list: IncidentList }) {
  const [chosen, setChosen] = useState<string | null>(null);
  const selected = list.episodes.find((e) => episodeKey(e) === chosen) ?? list.episodes[0];
  return (
    <div className="incident">
      <EpisodeStrip list={list} selected={selected} onSelect={(e) => setChosen(episodeKey(e))} />
      {selected === undefined ? null : selected.end === null ? (
        <div className="state state-empty" data-testid="incident-running">
          <strong>{selected.scenario}</strong> is on in {selected.service} since {formatClock(selected.start)}. The
          comparison appears when it is switched off.
        </div>
      ) : (
        <EpisodeAnalysis key={episodeKey(selected)} episode={selected} end={selected.end} />
      )}
    </div>
  );
}

function EpisodeAnalysis({ episode, end }: { episode: Episode; end: number }) {
  const [settled, setSettled] = useState(false);
  const fetcher = useCallback(
    async (signal: AbortSignal) => {
      const a = await api.incident(episode.scenario, episode.start, end, signal);
      if (phase(a.phases, 'after')?.complete) setSettled(true);
      return a;
    },
    [episode.scenario, episode.start, end],
  );
  const res = usePolled<IncidentAnalysis>(`incident|${episodeKey(episode)}`, fetcher, settled ? null : POLL_MS);
  if (res.data === undefined && res.error) {
    return (
      <div className="state state-error" role="alert">
        <p>
          <strong>Could not analyse this episode.</strong> {errorText(res.error)}
        </p>
        <button type="button" onClick={res.refresh}>
          Retry
        </button>
      </div>
    );
  }
  if (res.data === undefined) {
    return (
      <div className="state state-loading" role="status" aria-live="polite">
        <span className="spinner" aria-hidden="true" /> Comparing before, during and after…
      </div>
    );
  }
  return <Analysis a={res.data} />;
}

function Analysis({ a }: { a: IncidentAnalysis }) {
  const services = orderServices(a.phases.flatMap((p) => p.services.map((s) => s.service)));
  const after = phase(a.phases, 'after');
  const length = a.episode.end - a.episode.start;
  return (
    <div className="incident-analysis" data-testid="incident-analysis" data-scenario={a.scenario}>
      <Verdict a={a} />
      {after && !after.complete ? (
        <p className="state-stale" role="status" data-testid="incident-after-pending">
          After phase still being measured: {Math.round(phaseProgress(after, length) * 100)} %
        </p>
      ) : null}
      <div className="incident-grid">
        <SlopeChart
          title="p95 latency"
          testId="slope-p95"
          phases={a.phases}
          services={services}
          value={(s) => s?.p95Ms ?? null}
          format={formatMs}
          log
        />
        <SlopeChart
          title="Errors"
          testId="slope-errors"
          phases={a.phases}
          services={services}
          value={(s) => s?.errorRatio ?? null}
          format={formatPercent}
        />
        <TimeBars phases={a.phases} services={services} />
      </div>
      <Recovery phases={a.phases} services={services} />
      <OperationsTable phases={a.phases} />
      <ExampleTraces fault={phase(a.phases, 'fault')} />
    </div>
  );
}

function Recovery({ phases, services }: { phases: PhaseView[]; services: string[] }) {
  const baseline = phase(phases, 'baseline');
  const after = phase(phases, 'after');
  if (!after?.complete) return null;
  return (
    <ul className="recovery" data-testid="recovery" aria-label="Recovery after the fix">
      {services.map((s) => {
        const r = recovery(servicePhase(baseline, s), servicePhase(after, s));
        return (
          <li key={s} data-testid={`recovery-${s}`} data-recovery={r}>
            <span
              className={`badge ${r === 'recovered' ? 'badge-ok' : r === 'degraded' ? 'badge-error' : 'badge-muted'}`}
            >
              {s} {r === 'recovered' ? 'back to baseline' : r === 'degraded' ? 'still degraded' : 'no data'}
            </span>
          </li>
        );
      })}
    </ul>
  );
}

function ExampleTraces({ fault }: { fault: PhaseView | undefined }) {
  const d = useDashboard();
  if (!fault || (fault.slowestTraces.length === 0 && fault.errorTraces.length === 0)) return null;
  const ids = [...new Set([...fault.errorTraces.slice(0, 3), ...fault.slowestTraces.slice(0, 3)])];
  return (
    <p className="example-traces" data-testid="incident-traces">
      <span className="verdict-kicker">Traces during the fault</span>{' '}
      {ids.map((id) => (
        <button key={id} type="button" className="link-button mono" onClick={() => d.openTrace(id)}>
          {shortId(id)}
          {fault.errorTraces.includes(id) ? ' (error)' : ''}
        </button>
      ))}
      <span className="muted-inline"> · {fault.sampledTraces} sampled</span>
    </p>
  );
}
