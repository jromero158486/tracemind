package dev.tracemind.console;

import java.util.List;
import java.util.Map;

/** JSON shapes returned by the console API. Times are epoch microseconds (spans) or milliseconds (windows). */
final class Model {

    private Model() {
    }

    record SpanView(String traceId, String spanId, String parentSpanId, String service, String name, String kind,
            long startUs, long durationUs, boolean error, String statusMessage, Integer httpStatus, String requestId,
            Map<String, String> attributes) {

        long endUs() {
            return startUs + durationUs;
        }
    }

    record TraceSummary(String traceId, String rootService, String rootName, long startUs, long durationUs,
            int spanCount, List<String> services, int errorCount, Integer httpStatus, String requestId) {
    }

    record TraceDetail(String traceId, long startUs, long durationUs, List<String> services, List<SpanView> spans,
            List<String> warnings) {
    }

    record Window(long start, long end) {
    }

    record TraceList(Window window, int limit, boolean truncated, List<TraceSummary> traces, long fetchedAt) {
    }

    record ServiceNode(String service, int serverSpans, int serverErrors, Double p50Ms, Double p95Ms) {
    }

    record ServiceEdge(String source, String target, int calls, int errors, Double p50Ms, Double p95Ms) {
    }

    record Topology(Window window, int sampledTraces, int tracesPerServiceLimit, boolean truncated,
            List<ServiceNode> nodes, List<ServiceEdge> edges, long fetchedAt) {
    }

    record Point(long t, Double v) {
    }

    record ServiceMetrics(List<Point> requestRate, List<Point> errorRatio, List<Point> p50, List<Point> p95,
            List<Point> p99) {
    }

    record Metrics(Window window, long stepSeconds, String rateWindow, Map<String, String> queries,
            Map<String, ServiceMetrics> services, Long latestSampleAt, long fetchedAt) {
    }

    record UpstreamStatus(boolean up, long latencyMs, String detail) {
    }

    record Status(UpstreamStatus jaeger, UpstreamStatus prometheus, Map<String, String> scrapeTargets, long checkedAt) {
    }

    record Episode(String scenario, String service, long start, Long end, boolean active) {
    }

    record IncidentList(Window window, long resolutionMs, List<Episode> episodes, long fetchedAt) {
    }

    record ServicePhase(String service, Double requests, Double errorRatio, Double p50Ms, Double p95Ms, Double p99Ms,
            Double selfMsPerTrace, Double shareOfTime, Double errorOriginsPerTrace) {
    }

    record OperationPhase(String service, String operation, Double selfMsPerTrace, Double callsPerTrace) {
    }

    record PhaseView(String name, Window window, boolean complete, int sampledTraces, List<ServicePhase> services,
            List<OperationPhase> operations, List<String> slowestTraces, List<String> errorTraces) {
    }

    /** baseline/fault/after values of one measure; null where a phase has no data. */
    record Finding(String service, String operation, String callee, String measure, Double baseline, Double fault,
            Double after) {
    }

    record IncidentAnalysis(String scenario, String injectedService, Window episode, List<PhaseView> phases,
            Finding latencySource, Finding operationSource, Finding errorSource, Map<String, String> queries,
            long fetchedAt) {
    }
}
