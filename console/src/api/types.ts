// Mirrors dev.tracemind.console.Model (console-api). Span times are epoch µs, windows/points epoch ms.
export interface Span {
  traceId: string;
  spanId: string;
  parentSpanId: string | null;
  service: string;
  name: string;
  kind: 'server' | 'client' | 'internal' | 'producer' | 'consumer' | 'unspecified';
  startUs: number;
  durationUs: number;
  error: boolean;
  statusMessage: string | null;
  httpStatus: number | null;
  requestId: string | null;
  attributes: Record<string, string>;
}

export interface Window {
  start: number;
  end: number;
}

export interface TraceSummary {
  traceId: string;
  rootService: string;
  rootName: string;
  startUs: number;
  durationUs: number;
  spanCount: number;
  services: string[];
  errorCount: number;
  httpStatus: number | null;
  requestId: string | null;
}

export interface TraceList {
  window: Window;
  limit: number;
  truncated: boolean;
  traces: TraceSummary[];
  fetchedAt: number;
}

export interface TraceDetail {
  traceId: string;
  startUs: number;
  durationUs: number;
  services: string[];
  spans: Span[];
  warnings: string[];
}

export interface ServiceNode {
  service: string;
  serverSpans: number;
  serverErrors: number;
  p50Ms: number | null;
  p95Ms: number | null;
}

export interface ServiceEdge {
  source: string;
  target: string;
  calls: number;
  errors: number;
  p50Ms: number | null;
  p95Ms: number | null;
}

export interface Topology {
  window: Window;
  sampledTraces: number;
  tracesPerServiceLimit: number;
  truncated: boolean;
  nodes: ServiceNode[];
  edges: ServiceEdge[];
  fetchedAt: number;
}

export interface Point {
  t: number;
  v: number | null;
}

export interface ServiceMetrics {
  requestRate: Point[];
  errorRatio: Point[];
  p50: Point[];
  p95: Point[];
  p99: Point[];
}

export interface Metrics {
  window: Window;
  stepSeconds: number;
  rateWindow: string;
  queries: Record<string, string>;
  services: Record<string, ServiceMetrics>;
  latestSampleAt: number | null;
  fetchedAt: number;
}

export interface UpstreamStatus {
  up: boolean;
  latencyMs: number;
  detail: string;
}

export interface Status {
  jaeger: UpstreamStatus;
  prometheus: UpstreamStatus;
  scrapeTargets: Record<string, 'up' | 'down'>;
  checkedAt: number;
}

export interface Episode {
  scenario: string;
  service: string;
  start: number;
  end: number | null;
  active: boolean;
}

export interface IncidentList {
  window: Window;
  resolutionMs: number;
  episodes: Episode[];
  fetchedAt: number;
}

export interface ServicePhase {
  service: string;
  requests: number | null;
  errorRatio: number | null;
  p50Ms: number | null;
  p95Ms: number | null;
  p99Ms: number | null;
  selfMsPerTrace: number | null;
  shareOfTime: number | null;
  errorOriginsPerTrace: number | null;
}

export interface OperationPhase {
  service: string;
  operation: string;
  selfMsPerTrace: number | null;
  callsPerTrace: number | null;
}

export type PhaseName = 'baseline' | 'fault' | 'after';

export interface PhaseView {
  name: PhaseName;
  window: Window;
  complete: boolean;
  sampledTraces: number;
  services: ServicePhase[];
  operations: OperationPhase[];
  slowestTraces: string[];
  errorTraces: string[];
}

export interface Finding {
  service: string;
  operation: string | null;
  callee: string | null;
  measure: 'selfMsPerTrace' | 'errorOriginsPerTrace';
  baseline: number | null;
  fault: number | null;
  after: number | null;
}

export interface IncidentAnalysis {
  scenario: string;
  injectedService: string | null;
  episode: Window;
  phases: PhaseView[];
  latencySource: Finding | null;
  operationSource: Finding | null;
  errorSource: Finding | null;
  queries: Record<string, string>;
  fetchedAt: number;
}
