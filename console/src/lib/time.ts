export const MINUTE = 60_000;
export const MAX_RANGE_MS = 6 * 60 * MINUTE;
export const MIN_RANGE_MS = MINUTE;

export const PRESETS = [
  { id: '5m', label: 'Last 5 minutes', ms: 5 * MINUTE },
  { id: '15m', label: 'Last 15 minutes', ms: 15 * MINUTE },
  { id: '1h', label: 'Last 1 hour', ms: 60 * MINUTE },
  { id: '3h', label: 'Last 3 hours', ms: 180 * MINUTE },
  { id: '6h', label: 'Last 6 hours', ms: 360 * MINUTE },
] as const;

export type PresetId = (typeof PRESETS)[number]['id'];

export type TimeSelection =
  | { kind: 'relative'; preset: PresetId }
  | { kind: 'absolute'; start: number; end: number };

export function presetMs(id: PresetId): number {
  return PRESETS.find((p) => p.id === id)?.ms ?? 15 * MINUTE;
}

/** Resolves a selection to concrete epoch-ms bounds; relative ranges slide with `now`. */
export function resolveRange(selection: TimeSelection, now: number): { start: number; end: number } {
  if (selection.kind === 'absolute') return { start: selection.start, end: selection.end };
  const end = Math.floor(now / 1000) * 1000;
  return { start: end - presetMs(selection.preset), end };
}

/** Same rules as the console-api, so invalid custom ranges are caught before a request is made. */
export function validateRange(start: number, end: number, now: number): string | null {
  if (!Number.isFinite(start) || !Number.isFinite(end)) return 'Enter both a start and an end time.';
  if (end > now + MINUTE) return 'The end time must not be in the future.';
  if (end - start < MIN_RANGE_MS) return 'The range must be at least 1 minute and start before it ends.';
  if (end - start > MAX_RANGE_MS) return 'The range must not exceed 6 hours.';
  return null;
}

export function selectionKey(selection: TimeSelection): string {
  return selection.kind === 'relative' ? selection.preset : `${selection.start}-${selection.end}`;
}

/** Value for <input type="datetime-local"> in the browser's local time zone. */
export function toLocalInput(ms: number): string {
  const d = new Date(ms);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

export function fromLocalInput(value: string): number {
  return value ? new Date(value).getTime() : Number.NaN;
}
