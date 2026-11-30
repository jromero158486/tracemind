import type { Point } from '../api/types';

/**
 * Inserts explicit gaps where Prometheus returned no sample for longer than 1.5 steps, so lines are not drawn
 * across periods without data (e.g. a stopped service).
 */
export function withGaps(points: readonly Point[], stepMs: number): Point[] {
  const out: Point[] = [];
  let previous: Point | undefined;
  for (const point of [...points].sort((a, b) => a.t - b.t)) {
    if (previous && point.t - previous.t > stepMs * 1.5) {
      out.push({ t: previous.t + stepMs, v: null });
    }
    out.push(point);
    previous = point;
  }
  return out;
}

/** Value of the sample nearest to `t` (within one step), or null. */
export function valueAt(points: readonly Point[], t: number, stepMs: number): number | null {
  let best: Point | undefined;
  for (const point of points) {
    if (!best || Math.abs(point.t - t) < Math.abs(best.t - t)) best = point;
  }
  if (!best || Math.abs(best.t - t) > stepMs) return null;
  return best.v;
}

export function maxValue(series: readonly (readonly Point[])[]): number {
  let max = 0;
  for (const points of series) for (const p of points) if (p.v !== null && p.v > max) max = p.v;
  return max;
}
