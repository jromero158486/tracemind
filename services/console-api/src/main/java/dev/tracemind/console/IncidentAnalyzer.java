package dev.tracemind.console;

import dev.tracemind.console.Model.Episode;
import dev.tracemind.console.Model.Finding;
import dev.tracemind.console.Model.Point;
import dev.tracemind.console.Model.SpanView;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

/**
 * Turns the fault ground-truth gauge into episodes, and traces into a per-service account of where request time went
 * and where errors were raised. The localisation reads only span timings, parent links and status codes; it never
 * looks at the {@code app.fault.scenario} attribute or the gauge, so it can be checked against them.
 */
final class IncidentAnalyzer {

    /** A latency shift counts only if it is at least this many ms per request … */
    static final double MIN_LATENCY_DELTA_MS = 2.0;
    /** … and at least this fraction of the baseline value. */
    static final double MIN_LATENCY_DELTA_RATIO = 0.25;
    /** An error shift counts only if at least this fraction of requests gained an error origin. */
    static final double MIN_ERROR_DELTA = 0.01;

    private IncidentAnalyzer() {
    }

    /**
     * Groups runs of gauge value 1 into episodes. Bounds extend to the surrounding 0 samples to account for
     * switches between scrapes. An episode ending in a 1 sample is still active.
     */
    static List<Episode> episodes(List<Map.Entry<JsonNode, List<Point>>> series) {
        List<Episode> out = new ArrayList<>();
        for (Map.Entry<JsonNode, List<Point>> s : series) {
            String scenario = s.getKey().path("scenario").asString("");
            String instance = s.getKey().path("instance").asString("");
            String service = instance.contains(":") ? instance.substring(0, instance.indexOf(':')) : instance;
            Long start = null;
            Long lastOff = null;
            for (Point p : s.getValue()) {
                boolean on = p.v() != null && p.v() >= 1.0;
                if (on && start == null) {
                    start = lastOff != null ? lastOff : p.t();
                } else if (!on && start != null) {
                    out.add(new Episode(scenario, service, start, p.t(), false));
                    start = null;
                }
                lastOff = p.v() != null && !on ? Long.valueOf(p.t()) : null;
            }
            if (start != null) {
                out.add(new Episode(scenario, service, start, null, true));
            }
        }
        out.sort(Comparator.comparingLong(Episode::start).reversed());
        return out;
    }

    record Origin(String service, String operation, String callee) {
    }

    /** One trace: exclusive (self) time per service and per operation, and the spans where its errors began. */
    record TraceProfile(String traceId, long durationUs, boolean error, Map<String, Long> selfUsByService,
            Map<String, Long> selfUsByOperation, Map<String, Integer> callsByOperation, List<Origin> origins) {
    }

    static String operationKey(String service, String operation) {
        return service + "\u0000" + operation;
    }

    /**
     * Self time = the part of a span not covered by its children. Each span is first clipped to its parent's
     * (clipped) interval, so work that outlives the caller — e.g. catalog still running after checkout timed out —
     * counts only for the time the request actually waited. The self times of a trace then add up to its root span.
     */
    static TraceProfile profile(List<SpanView> spans) {
        Map<String, SpanView> byId = new HashMap<>();
        spans.forEach(s -> byId.putIfAbsent(s.spanId(), s));
        Map<String, List<SpanView>> children = new HashMap<>();
        List<SpanView> roots = new ArrayList<>();
        for (SpanView s : byId.values()) {
            if (s.parentSpanId() != null && byId.containsKey(s.parentSpanId())) {
                children.computeIfAbsent(s.parentSpanId(), k -> new ArrayList<>()).add(s);
            } else {
                roots.add(s);
            }
        }
        Map<String, Long> byService = new TreeMap<>();
        Map<String, Long> byOperation = new TreeMap<>();
        Map<String, Integer> calls = new TreeMap<>();
        List<Origin> origins = new ArrayList<>();
        long duration = 0;
        boolean error = false;
        record Frame(SpanView span, long from, long to) {
        }
        List<Frame> stack = new ArrayList<>();
        for (SpanView root : roots) {
            stack.add(new Frame(root, root.startUs(), root.endUs()));
            duration = Math.max(duration, root.durationUs());
        }
        while (!stack.isEmpty()) {
            Frame f = stack.removeLast();
            SpanView span = f.span();
            List<SpanView> kids = children.getOrDefault(span.spanId(), List.of());
            List<long[]> covered = new ArrayList<>();
            for (SpanView child : kids) {
                long from = Math.max(child.startUs(), f.from());
                long to = Math.min(child.endUs(), f.to());
                if (to > from) {
                    covered.add(new long[] {from, to});
                }
                stack.add(new Frame(child, from, Math.max(from, to)));
            }
            long self = Math.max(0, f.to() - f.from()) - union(covered);
            byService.merge(span.service(), self, Long::sum);
            String op = operationKey(span.service(), span.name());
            byOperation.merge(op, self, Long::sum);
            calls.merge(op, 1, Integer::sum);
            if (span.error()) {
                error = true;
                if (kids.stream().noneMatch(SpanView::error)) {
                    String callee = "client".equals(span.kind())
                            ? kids.stream().map(SpanView::service).filter(s -> !s.equals(span.service()))
                                    .findFirst().orElse(null)
                            : null;
                    origins.add(new Origin(span.service(), span.name(), callee));
                }
            }
        }
        String traceId = spans.isEmpty() ? "" : spans.getFirst().traceId();
        return new TraceProfile(traceId, duration, error, byService, byOperation, calls, origins);
    }

    private static long union(List<long[]> intervals) {
        intervals.sort(Comparator.comparingLong(a -> a[0]));
        long total = 0;
        long curFrom = Long.MIN_VALUE;
        long curTo = Long.MIN_VALUE;
        for (long[] i : intervals) {
            if (i[0] > curTo) {
                if (curTo > curFrom) {
                    total += curTo - curFrom;
                }
                curFrom = i[0];
                curTo = i[1];
            } else {
                curTo = Math.max(curTo, i[1]);
            }
        }
        if (curTo > curFrom) {
            total += curTo - curFrom;
        }
        return total;
    }

    /** Per-request averages over a sample of traces (a service absent from a trace contributes 0 for it). */
    record Aggregate(int traces, Map<String, Double> selfMsPerTrace, Map<String, Double> shareOfTime,
            Map<String, Double> originsPerTrace, Map<String, Double> operationSelfMsPerTrace,
            Map<String, Double> operationCallsPerTrace, Map<String, Map<Origin, Integer>> originCounts,
            List<String> slowestTraces, List<String> errorTraces) {

        static final Aggregate EMPTY = aggregate(List.of());
    }

    static Aggregate aggregate(Collection<List<SpanView>> traces) {
        List<TraceProfile> profiles = traces.stream().filter(t -> !t.isEmpty()).map(IncidentAnalyzer::profile)
                .toList();
        int n = profiles.size();
        Map<String, Long> self = new TreeMap<>();
        Map<String, Long> opSelf = new TreeMap<>();
        Map<String, Long> opCalls = new TreeMap<>();
        Map<String, Map<Origin, Integer>> originCounts = new TreeMap<>();
        for (TraceProfile p : profiles) {
            p.selfUsByService().forEach((k, v) -> self.merge(k, v, Long::sum));
            p.selfUsByOperation().forEach((k, v) -> opSelf.merge(k, v, Long::sum));
            p.callsByOperation().forEach((k, v) -> opCalls.merge(k, (long) v, Long::sum));
            p.origins().forEach(o -> originCounts.computeIfAbsent(o.service(), k -> new HashMap<>())
                    .merge(o, 1, Integer::sum));
        }
        long total = self.values().stream().mapToLong(Long::longValue).sum();
        Map<String, Double> perTrace = perTrace(self, n, 1000.0);
        Map<String, Double> share = new TreeMap<>();
        self.forEach((k, v) -> share.put(k, total == 0 ? 0.0 : (double) v / total));
        Map<String, Double> origins = new TreeMap<>();
        originCounts.forEach((k, v) -> origins.put(k,
                n == 0 ? 0.0 : v.values().stream().mapToInt(Integer::intValue).sum() / (double) n));
        List<String> slowest = profiles.stream().sorted(Comparator.comparingLong(TraceProfile::durationUs).reversed())
                .limit(5).map(TraceProfile::traceId).toList();
        List<String> errors = profiles.stream().filter(TraceProfile::error)
                .sorted(Comparator.comparingLong(TraceProfile::durationUs).reversed())
                .limit(5).map(TraceProfile::traceId).toList();
        return new Aggregate(n, perTrace, share, origins, perTrace(opSelf, n, 1000.0), perTrace(opCalls, n, 1.0),
                originCounts, slowest, errors);
    }

    private static Map<String, Double> perTrace(Map<String, Long> sums, int n, double divisor) {
        Map<String, Double> out = new TreeMap<>();
        sums.forEach((k, v) -> out.put(k, n == 0 ? 0.0 : v / divisor / n));
        return out;
    }

    /** The service whose self time per request rose the most, if it rose by more than noise. */
    static Finding latencySource(Aggregate baseline, Aggregate fault, Aggregate after) {
        return largestRise(baseline, fault, after, Aggregate::selfMsPerTrace, "selfMsPerTrace",
                (b, d) -> d >= MIN_LATENCY_DELTA_MS && d >= MIN_LATENCY_DELTA_RATIO * b,
                key -> new String[] {key, null});
    }

    /** The operation (service + span name) whose self time per request rose the most. */
    static Finding operationSource(Aggregate baseline, Aggregate fault, Aggregate after) {
        return largestRise(baseline, fault, after, Aggregate::operationSelfMsPerTrace, "selfMsPerTrace",
                (b, d) -> d >= MIN_LATENCY_DELTA_MS && d >= MIN_LATENCY_DELTA_RATIO * b,
                key -> key.split("\u0000", 2));
    }

    /** The service where the most additional errors began, with its most frequent originating span. */
    static Finding errorSource(Aggregate baseline, Aggregate fault, Aggregate after) {
        Finding f = largestRise(baseline, fault, after, Aggregate::originsPerTrace, "errorOriginsPerTrace",
                (b, d) -> d >= MIN_ERROR_DELTA, key -> new String[] {key, null});
        if (f == null) {
            return null;
        }
        Origin top = fault.originCounts().getOrDefault(f.service(), Map.of()).entrySet().stream()
                .max(Map.Entry.<Origin, Integer>comparingByValue()
                        .thenComparing(e -> e.getKey().operation(), Comparator.reverseOrder()))
                .map(Map.Entry::getKey).orElse(null);
        return new Finding(f.service(), top == null ? null : top.operation(), top == null ? null : top.callee(),
                f.measure(), f.baseline(), f.fault(), f.after());
    }

    private interface Significant {
        boolean test(double baseline, double delta);
    }

    private static Finding largestRise(Aggregate baseline, Aggregate fault, Aggregate after,
            Function<Aggregate, Map<String, Double>> measure, String name, Significant significant,
            Function<String, String[]> split) {
        String best = null;
        double bestDelta = 0;
        for (Map.Entry<String, Double> e : measure.apply(fault).entrySet()) {
            double b = measure.apply(baseline).getOrDefault(e.getKey(), 0.0);
            double delta = e.getValue() - b;
            if (delta > bestDelta && significant.test(b, delta)) {
                best = e.getKey();
                bestDelta = delta;
            }
        }
        if (best == null || fault.traces() == 0) {
            return null;
        }
        String[] parts = split.apply(best);
        return new Finding(parts[0], parts.length > 1 ? parts[1] : null, null, name,
                baseline.traces() == 0 ? null : measure.apply(baseline).getOrDefault(best, 0.0),
                measure.apply(fault).get(best),
                after.traces() == 0 ? null : measure.apply(after).getOrDefault(best, 0.0));
    }
}
