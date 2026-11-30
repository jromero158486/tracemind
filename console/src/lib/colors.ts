// Okabe–Ito hues (colour-blind safe), lightened for the dark background. Colour is never the only cue.
const FIXED: Record<string, string> = {
  gateway: '#56B4E9',
  checkout: '#E69F00',
  catalog: '#2EC4A0',
};
const FALLBACK = ['#CC79A7', '#F0E442', '#A9B4C0', '#D98CFF', '#C2C27A'];

export function serviceColor(service: string, all: readonly string[] = []): string {
  const fixed = FIXED[service];
  if (fixed) return fixed;
  const others = [...all].filter((s) => !(s in FIXED)).sort();
  const index = Math.max(0, others.indexOf(service));
  return FALLBACK[index % FALLBACK.length] ?? '#A9B4C0';
}

export const QUANTILE_DASH: Record<'p50' | 'p95' | 'p99', string | undefined> = {
  p50: undefined,
  p95: '6 3',
  p99: '2 3',
};
