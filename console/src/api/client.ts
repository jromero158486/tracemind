import type { IncidentAnalysis, IncidentList, Metrics, Status, Topology, TraceDetail, TraceList } from './types';

const TIMEOUT_MS = 15_000;

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly upstream: string | undefined;

  constructor(status: number, code: string, message: string, upstream?: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.upstream = upstream;
  }
}

type Params = Record<string, string | number | boolean | undefined>;

async function getJson<T>(path: string, params: Params, signal: AbortSignal): Promise<T> {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== '') query.set(key, String(value));
  }
  const url = query.size > 0 ? `${path}?${query.toString()}` : path;
  let response: Response;
  try {
    response = await fetch(url, {
      signal: AbortSignal.any([signal, AbortSignal.timeout(TIMEOUT_MS)]),
      headers: { Accept: 'application/json' },
    });
  } catch (err) {
    if (signal.aborted) throw err;
    throw new ApiError(0, 'network_error', 'The console API is unreachable');
  }
  if (!response.ok) {
    let detail = `Request failed with HTTP ${response.status}`;
    let code = 'http_error';
    let upstream: string | undefined;
    try {
      const problem = (await response.json()) as { detail?: string; error?: string; upstream?: string };
      detail = problem.detail ?? detail;
      code = problem.error ?? code;
      upstream = problem.upstream;
    } catch {
      // non-JSON error body (e.g. proxy error page)
    }
    throw new ApiError(response.status, code, detail, upstream);
  }
  return (await response.json()) as T;
}

export interface RangeQuery {
  start: number;
  end: number;
}

export const api = {
  status: (signal: AbortSignal) => getJson<Status>('/api/v1/status', {}, signal),
  services: (signal: AbortSignal) => getJson<{ services: string[] }>('/api/v1/services', {}, signal),
  topology: (range: RangeQuery, signal: AbortSignal) =>
    getJson<Topology>('/api/v1/topology', { ...range }, signal),
  metrics: (range: RangeQuery, services: string[], signal: AbortSignal) =>
    getJson<Metrics>('/api/v1/metrics', { ...range, services: services.join(',') }, signal),
  traces: (range: RangeQuery, services: string[], errorsOnly: boolean, limit: number, signal: AbortSignal) =>
    getJson<TraceList>(
      '/api/v1/traces',
      { ...range, services: services.join(','), errorsOnly: errorsOnly || undefined, limit },
      signal,
    ),
  incidents: (range: RangeQuery, signal: AbortSignal) =>
    getJson<IncidentList>('/api/v1/incidents', { ...range }, signal),
  incident: (scenario: string, start: number, end: number, signal: AbortSignal) =>
    getJson<IncidentAnalysis>('/api/v1/incidents/analysis', { scenario, start, end }, signal),
  trace: (traceId: string, signal: AbortSignal) =>
    getJson<TraceDetail>(`/api/v1/traces/${encodeURIComponent(traceId)}`, {}, signal),
};
