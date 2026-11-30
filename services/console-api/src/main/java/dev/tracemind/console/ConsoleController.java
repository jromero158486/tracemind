package dev.tracemind.console;

import dev.tracemind.console.Model.Metrics;
import dev.tracemind.console.Model.Point;
import dev.tracemind.console.Model.ServiceMetrics;
import dev.tracemind.console.Model.SpanView;
import dev.tracemind.console.Model.Status;
import dev.tracemind.console.Model.Topology;
import dev.tracemind.console.Model.TraceDetail;
import dev.tracemind.console.Model.TraceList;
import dev.tracemind.console.Model.TraceSummary;
import dev.tracemind.console.Model.UpstreamStatus;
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
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Read-only console API. All endpoints are GET, parameter-validated and bounded in time range and result size. */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
class ConsoleController {

    private final JaegerClient jaeger;
    private final PrometheusClient prometheus;
    private final ConsoleProperties properties;
    private final MetricQueries queries;
    private final Clock clock;

    ConsoleController(JaegerClient jaeger, PrometheusClient prometheus, ConsoleProperties properties, Clock clock) {
        this.jaeger = jaeger;
        this.prometheus = prometheus;
        this.properties = properties;
        this.queries = new MetricQueries(properties.metricPrefix());
        this.clock = clock;
    }

    @GetMapping("/status")
    Status status() {
        UpstreamStatus jaegerStatus = probe(() -> jaeger.services().size() + " services known");
        Map<String, String> targets = new TreeMap<>();
        UpstreamStatus promStatus = probe(() -> {
            for (Map.Entry<JsonNode, Double> sample : prometheus.query("up")) {
                String job = sample.getKey().path("job").asString("");
                String instance = sample.getKey().path("instance").asString("");
                targets.put(job + "/" + instance, sample.getValue() != null && sample.getValue() == 1.0 ? "up" : "down");
            }
            return targets.size() + " scrape targets";
        });
        return new Status(jaegerStatus, promStatus, targets, clock.millis());
    }

    @GetMapping("/services")
    Map<String, List<String>> services() {
        return Map.of("services", jaeger.knownServices());
    }

    @GetMapping("/traces")
    TraceList traces(@RequestParam(required = false) Long start, @RequestParam(required = false) Long end,
            @RequestParam(required = false) String services, @RequestParam(required = false) Integer limit,
            @RequestParam(defaultValue = "false") boolean errorsOnly) {
        TimeWindow window = window(start, end);
        List<String> filter = RequestParams.services(services);
        int max = RequestParams.limit(limit, 50, properties.maxTraces());
        // Errors may originate in a different service from the selected one.
        TreeSet<String> targets = new TreeSet<>(errorsOnly || filter.isEmpty() ? jaeger.knownServices() : filter);
        targets.addAll(filter);
        List<List<SpanView>> perService = Parallel.map(List.copyOf(targets),
                s -> jaeger.search(s, window, max, errorsOnly));
        boolean truncated = perService.stream().anyMatch(spans -> TraceAssembler.byTrace(spans).size() >= max);
        List<TraceSummary> summaries = TraceAssembler.byTrace(perService.stream().flatMap(List::stream).toList())
                .values().stream()
                .map(TraceAssembler::summarize)
                .filter(t -> filter.isEmpty() || t.services().stream().anyMatch(filter::contains))
                .filter(t -> !errorsOnly || t.errorCount() > 0)
                .sorted(Comparator.comparingLong(TraceSummary::startUs).reversed())
                .limit(max)
                .toList();
        return new TraceList(window.json(), max, truncated, summaries, clock.millis());
    }

    @GetMapping("/traces/{traceId}")
    TraceDetail trace(@PathVariable String traceId) {
        String id = RequestParams.traceId(traceId);
        return jaeger.trace(id).map(TraceAssembler::detail).orElseThrow(() -> new TraceNotFoundException(id));
    }

    @GetMapping("/topology")
    Topology topology(@RequestParam(required = false) Long start, @RequestParam(required = false) Long end) {
        TimeWindow window = window(start, end);
        int perService = properties.topologyTracesPerService();
        List<List<SpanView>> results = Parallel.map(jaeger.knownServices(), s -> jaeger.search(s, window, perService));
        boolean truncated = results.stream().anyMatch(spans -> TraceAssembler.byTrace(spans).size() >= perService);
        Map<String, List<SpanView>> traces = TraceAssembler.byTrace(results.stream().flatMap(List::stream).toList());
        TopologyBuilder.Result graph = TopologyBuilder.build(traces.values());
        return new Topology(window.json(), traces.size(), perService, truncated, graph.nodes(), graph.edges(),
                clock.millis());
    }

    @GetMapping("/metrics")
    Metrics metrics(@RequestParam(required = false) Long start, @RequestParam(required = false) Long end,
            @RequestParam(required = false) String services) {
        TimeWindow window = window(start, end);
        List<String> filter = RequestParams.services(services);
        Duration step = MetricQueries.step(window.length(), properties.scrapeInterval());
        Duration rateWindow = MetricQueries.rateWindow(step, properties.scrapeInterval());
        Map<String, String> promql = new LinkedHashMap<>();
        promql.put("requestRate", queries.requestRate(filter, rateWindow));
        promql.put("errorRatio", queries.errorRatio(filter, rateWindow));
        promql.put("p50", queries.latencyQuantile(0.5, filter, rateWindow));
        promql.put("p95", queries.latencyQuantile(0.95, filter, rateWindow));
        promql.put("p99", queries.latencyQuantile(0.99, filter, rateWindow));
        List<String> keys = List.copyOf(promql.keySet());
        List<Map<String, List<Point>>> results = Parallel.map(keys,
                k -> prometheus.queryRange(promql.get(k), window.start(), window.end(), step));
        Map<String, Map<String, List<Point>>> byKey = new LinkedHashMap<>();
        for (int i = 0; i < keys.size(); i++) {
            byKey.put(keys.get(i), results.get(i));
        }
        TreeSet<String> serviceNames = new TreeSet<>();
        results.forEach(r -> serviceNames.addAll(r.keySet()));
        serviceNames.remove("");
        Map<String, ServiceMetrics> perService = new TreeMap<>();
        for (String service : serviceNames) {
            perService.put(service, new ServiceMetrics(
                    series(byKey, "requestRate", service), series(byKey, "errorRatio", service),
                    series(byKey, "p50", service), series(byKey, "p95", service), series(byKey, "p99", service)));
        }
        Long latest = byKey.get("requestRate").values().stream().flatMap(List::stream)
                .filter(p -> p.v() != null).map(Point::t).max(Long::compare).orElse(null);
        return new Metrics(window.json(), step.toSeconds(), MetricQueries.prom(rateWindow), promql, perService,
                latest, clock.millis());
    }

    private static List<Point> series(Map<String, Map<String, List<Point>>> byKey, String key, String service) {
        return byKey.get(key).getOrDefault(service, List.of());
    }

    private TimeWindow window(Long start, Long end) {
        return RequestParams.window(start, end, Instant.now(clock), properties.maxRange());
    }

    private interface Probe {
        String run();
    }

    private UpstreamStatus probe(Probe probe) {
        long t0 = System.nanoTime();
        try {
            String detail = probe.run();
            return new UpstreamStatus(true, (System.nanoTime() - t0) / 1_000_000, detail);
        } catch (UpstreamException e) {
            return new UpstreamStatus(false, (System.nanoTime() - t0) / 1_000_000, e.getMessage());
        }
    }

}
