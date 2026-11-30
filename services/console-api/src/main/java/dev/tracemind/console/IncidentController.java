package dev.tracemind.console;

import dev.tracemind.console.IncidentAnalyzer.Aggregate;
import dev.tracemind.console.Model.Episode;
import dev.tracemind.console.Model.IncidentAnalysis;
import dev.tracemind.console.Model.IncidentList;
import dev.tracemind.console.Model.OperationPhase;
import dev.tracemind.console.Model.PhaseView;
import dev.tracemind.console.Model.ServicePhase;
import dev.tracemind.console.Model.SpanView;
import dev.tracemind.console.RequestParams.TimeWindow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Future;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Read-only incident view: fault episodes from the ground-truth gauge, and for one episode a baseline / fault / after
 * comparison from span metrics (all requests, bucket-estimated percentiles) and sampled traces (where time went).
 */
@RestController
@RequestMapping(path = "/api/v1/incidents", produces = MediaType.APPLICATION_JSON_VALUE)
class IncidentController {

    /** Leaves a gap between baseline traffic and the observed switch-on. */
    static final Duration BASELINE_GAP = Duration.ofSeconds(5);
    /** The after phase starts this long after the switch-off: in-flight requests (3 s timeouts) finish first. */
    static final Duration SETTLE = Duration.ofSeconds(10);
    static final int SLICES = 4;
    static final int TRACES_PER_SLICE = 25;

    private final JaegerClient jaeger;
    private final PrometheusClient prometheus;
    private final ConsoleProperties properties;
    private final MetricQueries queries;
    private final Clock clock;

    IncidentController(JaegerClient jaeger, PrometheusClient prometheus, ConsoleProperties properties, Clock clock) {
        this.jaeger = jaeger;
        this.prometheus = prometheus;
        this.properties = properties;
        this.queries = new MetricQueries(properties.metricPrefix());
        this.clock = clock;
    }

    @GetMapping
    IncidentList incidents(@RequestParam(required = false) Long start, @RequestParam(required = false) Long end) {
        TimeWindow window = RequestParams.window(start, end, Instant.now(clock), properties.maxRange());
        Duration step = properties.scrapeInterval();
        List<Episode> episodes = IncidentAnalyzer.episodes(
                prometheus.queryRangeSeries(MetricQueries.faultActive(), window.start(), window.end(), step));
        return new IncidentList(window.json(), step.toMillis(), episodes, clock.millis());
    }

    private record PhaseWindow(String name, Instant start, Instant end, boolean complete) {
    }

    @GetMapping("/analysis")
    IncidentAnalysis analysis(@RequestParam(required = false) String scenario,
            @RequestParam(required = false) Long start, @RequestParam(required = false) Long end) {
        String name = RequestParams.scenario(scenario);
        Instant now = Instant.ofEpochMilli(clock.millis());
        TimeWindow episode = RequestParams.episode(start, end, now);
        Duration length = episode.length();
        Instant afterStart = episode.end().plus(SETTLE);
        Instant afterEnd = afterStart.plus(length);
        Instant measuredAfterEnd = afterEnd;
        if (now.isBefore(afterStart)) {
            measuredAfterEnd = afterStart;
        } else if (now.isBefore(afterEnd)) {
            measuredAfterEnd = now;
        }
        PhaseWindow baselineWindow = new PhaseWindow("baseline", episode.start().minus(BASELINE_GAP).minus(length),
                episode.start().minus(BASELINE_GAP), true);
        PhaseWindow faultWindow = new PhaseWindow("fault", episode.start(), episode.end(), true);
        PhaseWindow afterWindow = new PhaseWindow("after", afterStart, measuredAfterEnd, !afterEnd.isAfter(now));
        List<String> services = jaeger.knownServices();
        String truthQuery = "max by (instance) (max_over_time(tracemind_fault_active{scenario=\"" + name + "\"}["
                + MetricQueries.prom(length.plus(properties.scrapeInterval())) + "]))";

        try (Parallel tasks = new Parallel()) {
            Future<PhaseResult> baselineTask = tasks.submit(() -> analyzePhase(baselineWindow, services));
            Future<PhaseResult> faultTask = tasks.submit(() -> analyzePhase(faultWindow, services));
            Future<PhaseResult> afterTask = tasks.submit(() -> analyzePhase(afterWindow, services));
            Future<List<Map.Entry<JsonNode, Double>>> truthTask =
                    tasks.submit(() -> prometheus.query(truthQuery, episode.end()));
            PhaseResult baseline = tasks.await(baselineTask);
            PhaseResult fault = tasks.await(faultTask);
            PhaseResult after = tasks.await(afterTask);
            String injected = tasks.await(truthTask).stream()
                    .filter(e -> e.getValue() != null && e.getValue() >= 1.0)
                    .map(e -> e.getKey().path("instance").asString(""))
                    .map(i -> i.contains(":") ? i.substring(0, i.indexOf(':')) : i)
                    .findFirst().orElse(null);

            Map<String, String> promql = new LinkedHashMap<>();
            List<PhaseView> phases = new ArrayList<>();
            for (PhaseResult result : List.of(baseline, fault, after)) {
                phases.add(phase(result));
                promql.putAll(result.queries());
            }
            promql.put("groundTruth", truthQuery + " @ " + PrometheusClient.seconds(episode.end()));
            return new IncidentAnalysis(name, injected, episode.json(), phases,
                    IncidentAnalyzer.latencySource(baseline.traces(), fault.traces(), after.traces()),
                    IncidentAnalyzer.operationSource(baseline.traces(), fault.traces(), after.traces()),
                    IncidentAnalyzer.errorSource(baseline.traces(), fault.traces(), after.traces()),
                    promql, clock.millis());
        }
    }

    private record PhaseResult(PhaseWindow window, Map<String, Map<String, Double>> metrics,
            Aggregate traces, Map<String, String> queries) {
        Double metric(String name, String service) {
            return metrics.getOrDefault(name, Map.of()).get(service);
        }
    }

    private PhaseResult analyzePhase(PhaseWindow window, List<String> services) {
        Duration span = Duration.between(window.start(), window.end());
        if (span.isZero()) {
            return new PhaseResult(window, Map.of(), Aggregate.EMPTY, Map.of());
        }
        Map<String, String> queries = new LinkedHashMap<>();
        queries.put("requests", this.queries.phaseCalls(span, false));
        queries.put("errors", this.queries.phaseCalls(span, true));
        queries.put("p50", this.queries.phaseQuantile(0.5, span));
        queries.put("p95", this.queries.phaseQuantile(0.95, span));
        queries.put("p99", this.queries.phaseQuantile(0.99, span));

        try (Parallel tasks = new Parallel()) {
            Map<String, Future<Map<String, Double>>> metricTasks = new LinkedHashMap<>();
            queries.forEach((name, query) -> metricTasks.put(name,
                    tasks.submit(() -> byService(prometheus.query(query, window.end())))));
            Future<Aggregate> traces = tasks.submit(() -> sample(services, window));
            Map<String, Map<String, Double>> metrics = new LinkedHashMap<>();
            metricTasks.forEach((name, task) -> metrics.put(name, tasks.await(task)));
            Map<String, String> evaluatedQueries = new LinkedHashMap<>();
            queries.forEach((name, query) -> evaluatedQueries.put(window.name() + "." + name,
                    query + " @ " + PrometheusClient.seconds(window.end())));
            return new PhaseResult(window, metrics, tasks.await(traces), evaluatedQueries);
        }
    }

    private static PhaseView phase(PhaseResult result) {
        PhaseWindow w = result.window();
        Aggregate traces = result.traces();
        TreeSet<String> names = new TreeSet<>();
        result.metrics().values().forEach(m -> names.addAll(m.keySet()));
        names.addAll(traces.selfMsPerTrace().keySet());
        names.remove("");
        List<ServicePhase> services = new ArrayList<>();
        for (String s : names) {
            Double requests = result.metric("requests", s);
            Double errors = result.metric("errors", s);
            Double ratio = requests == null || requests <= 0 ? null : (errors == null ? 0.0 : errors) / requests;
            services.add(new ServicePhase(s, requests, ratio, result.metric("p50", s), result.metric("p95", s),
                    result.metric("p99", s), traces.traces() == 0 ? null : traces.selfMsPerTrace().getOrDefault(s, 0.0),
                    traces.traces() == 0 ? null : traces.shareOfTime().getOrDefault(s, 0.0),
                    traces.traces() == 0 ? null : traces.originsPerTrace().getOrDefault(s, 0.0)));
        }
        List<OperationPhase> operations = traces.operationSelfMsPerTrace().entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(12)
                .map(e -> {
                    String[] parts = e.getKey().split("\u0000", 2);
                    return new OperationPhase(parts[0], parts[1], e.getValue(),
                            traces.operationCallsPerTrace().get(e.getKey()));
                })
                .toList();
        return new PhaseView(w.name(), new Model.Window(w.start().toEpochMilli(), w.end().toEpochMilli()),
                w.complete(), traces.traces(), services, operations, traces.slowestTraces(), traces.errorTraces());
    }

    private static Map<String, Double> byService(List<Map.Entry<JsonNode, Double>> samples) {
        Map<String, Double> out = new TreeMap<>();
        for (Map.Entry<JsonNode, Double> e : samples) {
            out.put(e.getKey().path("service_name").asString(""), e.getValue());
        }
        return out;
    }

    /** Traces spread over the phase: {@value #SLICES} equal slices, newest {@value #TRACES_PER_SLICE} per service. */
    private Aggregate sample(List<String> services, PhaseWindow w) {
        long from = w.start().toEpochMilli();
        int slices = (int) Math.min(SLICES, w.end().toEpochMilli() - from);
        if (slices <= 0) {
            return Aggregate.EMPTY;
        }
        long slice = (w.end().toEpochMilli() - from) / slices;
        List<SearchWindow> searches = new ArrayList<>();
        for (int i = 0; i < slices; i++) {
            TimeWindow tw = new TimeWindow(Instant.ofEpochMilli(from + i * slice),
                    Instant.ofEpochMilli(i == slices - 1 ? w.end().toEpochMilli() : from + (i + 1) * slice));
            for (String s : services) {
                searches.add(new SearchWindow(s, tw));
            }
        }
        List<SpanView> spans = Parallel.map(searches,
                search -> jaeger.search(search.service(), search.window(), TRACES_PER_SLICE))
                .stream().flatMap(List::stream).toList();
        long startUs = w.start().toEpochMilli() * 1000;
        long endUs = w.end().toEpochMilli() * 1000;
        Map<String, List<SpanView>> traces = TraceAssembler.byTrace(spans);
        List<List<SpanView>> inPhase = traces.values().stream()
                .filter(t -> {
                    long rootStart = TraceAssembler.root(t).startUs();
                    return rootStart >= startUs && rootStart < endUs;
                })
                .sorted(Comparator.comparingLong(t -> t.getFirst().startUs()))
                .toList();
        return IncidentAnalyzer.aggregate(inPhase);
    }

    private record SearchWindow(String service, TimeWindow window) {
    }
}
