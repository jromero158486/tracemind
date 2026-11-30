import type { Episode, PhaseName, PhaseView, ServicePhase } from '../api/types';

export const PHASES: { name: PhaseName; label: string }[] = [
  { name: 'baseline', label: 'Before' },
  { name: 'fault', label: 'During' },
  { name: 'after', label: 'After' },
];

export function episodeKey(e: Pick<Episode, 'scenario' | 'start'>): string {
  return `${e.scenario}@${e.start}`;
}

export function phase(phases: PhaseView[], name: PhaseName): PhaseView | undefined {
  return phases.find((p) => p.name === name);
}

export function servicePhase(p: PhaseView | undefined, service: string): ServicePhase | undefined {
  return p?.services.find((s) => s.service === service);
}

/** Services in request order when known (gateway → checkout → catalog), others alphabetically after. */
export function orderServices(services: Iterable<string>): string[] {
  const order = ['gateway', 'checkout', 'catalog'];
  return [...new Set(services)].sort((a, b) => {
    const ia = order.indexOf(a);
    const ib = order.indexOf(b);
    if (ia >= 0 || ib >= 0) return (ia < 0 ? 99 : ia) - (ib < 0 ? 99 : ib);
    return a.localeCompare(b);
  });
}

export type Recovery = 'recovered' | 'degraded' | 'unknown';

/**
 * After the fix, a service counts as recovered when its p95 is within 25 % (or 5 ms) of the baseline p95 and its
 * error ratio is at most one percentage point above the baseline.
 */
export function recovery(baseline: ServicePhase | undefined, after: ServicePhase | undefined): Recovery {
  if (!baseline || !after || baseline.p95Ms === null || after.p95Ms === null) return 'unknown';
  const latencyOk = after.p95Ms <= Math.max(baseline.p95Ms * 1.25, baseline.p95Ms + 5);
  const errorsOk = (after.errorRatio ?? 0) <= (baseline.errorRatio ?? 0) + 0.01;
  return latencyOk && errorsOk ? 'recovered' : 'degraded';
}

/** "+1.83 s", "−0.4 ms", "×690" style change between two per-request values. */
export function factor(before: number | null, during: number | null): string {
  if (before === null || during === null) return '';
  if (before <= 0) return during > 0 ? 'new' : '';
  const f = during / before;
  if (f >= 1.95) return `×${f >= 100 ? Math.round(f) : f.toFixed(f >= 10 ? 0 : 1)}`;
  return '';
}

export function phaseProgress(p: PhaseView | undefined, episodeLengthMs: number): number {
  if (!p) return 0;
  return Math.min(1, Math.max(0, (p.window.end - p.window.start) / episodeLengthMs));
}

/** Spaces labels by the requested gap and shifts the group below the upper bound. */
export function dodge(items: { key: string; y: number }[], gap: number, max: number): Map<string, number> {
  const sorted = [...items].sort((a, b) => a.y - b.y).map((i) => ({ ...i }));
  for (let i = 1; i < sorted.length; i++) sorted[i]!.y = Math.max(sorted[i]!.y, sorted[i - 1]!.y + gap);
  const over = sorted.length > 0 ? sorted[sorted.length - 1]!.y - max : 0;
  if (over > 0) for (const it of sorted) it.y -= over;
  return new Map(sorted.map((i) => [i.key, i.y]));
}
