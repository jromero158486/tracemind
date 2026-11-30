export interface FreshnessInput {
  now: number;
  lastSuccessAt: number | undefined;
  refreshIntervalMs: number | null;
  refreshFailed: boolean;
  latestSampleAt?: number | null;
  sampleMaxAgeMs?: number;
}

/**
 * Why the data on screen may no longer reflect the system, or null when it is fresh.
 * - the last refresh failed but older data is still shown;
 * - auto-refresh is on but no successful refresh happened for 3 intervals;
 * - the newest metric sample is older than `sampleMaxAgeMs` (scraping or export stopped).
 */
export function staleReason(input: FreshnessInput): string | null {
  const { now, lastSuccessAt } = input;
  if (lastSuccessAt === undefined) return null;
  const since = new Date(lastSuccessAt).toLocaleTimeString('en-GB', { hour12: false });
  if (input.refreshFailed) return `Refresh failed; showing data from ${since}.`;
  if (input.refreshIntervalMs !== null && now - lastSuccessAt > input.refreshIntervalMs * 3) {
    return `No successful refresh since ${since}.`;
  }
  if (input.latestSampleAt !== undefined && input.sampleMaxAgeMs !== undefined && input.refreshIntervalMs !== null) {
    if (input.latestSampleAt === null) return null;
    const age = now - input.latestSampleAt;
    if (age > input.sampleMaxAgeMs) {
      return `Newest metric sample is ${Math.round(age / 1000)} s old; scraping or export may have stopped.`;
    }
  }
  return null;
}
