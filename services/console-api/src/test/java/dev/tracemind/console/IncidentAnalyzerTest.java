package dev.tracemind.console;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.console.IncidentAnalyzer.Aggregate;
import dev.tracemind.console.IncidentAnalyzer.Origin;
import dev.tracemind.console.IncidentAnalyzer.TraceProfile;
import dev.tracemind.console.Model.Episode;
import dev.tracemind.console.Model.Finding;
import dev.tracemind.console.Model.Point;
import dev.tracemind.console.Model.SpanView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class IncidentAnalyzerTest {

    private static SpanView span(String trace, String id, String parent, String service, String name, String kind,
            long startMs, double durationMs, boolean error) {
        return new SpanView(trace, id, parent, service, name, kind, startMs * 1000, Math.round(durationMs * 1000),
                error, null, null, null, Map.of());
    }

    /** gateway → checkout → catalog, with a configurable catalog DB time and optional failures. */
    private static List<SpanView> checkout(String trace, double dbMs, int dbCalls, boolean catalogOutlivesTimeout,
            boolean pricingError) {
        List<SpanView> spans = new ArrayList<>();
        double catalogMs = 1 + dbMs * dbCalls;
        double total = catalogOutlivesTimeout ? 3000 : catalogMs + 4;
        spans.add(span(trace, "g1", null, "gateway", "http post /api/checkout", "server", 0, total + 2,
                catalogOutlivesTimeout || pricingError));
        spans.add(span(trace, "g2", "g1", "gateway", "http post", "client", 1, total,
                catalogOutlivesTimeout || pricingError));
        spans.add(span(trace, "c1", "g2", "checkout", "http post /api/orders", "server", 1, total,
                catalogOutlivesTimeout || pricingError));
        spans.add(span(trace, "c2", "c1", "checkout", "http post", "client", 2, catalogOutlivesTimeout ? 2999 : catalogMs,
                catalogOutlivesTimeout));
        spans.add(span(trace, "k1", "c2", "catalog", "http post /api/products/{sku}/reservations", "server", 2,
                catalogOutlivesTimeout ? 3500 : catalogMs, false));
        for (int i = 0; i < dbCalls; i++) {
            spans.add(span(trace, "d" + i, "k1", "catalog", "db select_sales_30d", "internal",
                    2 + (long) (i * dbMs), dbMs, false));
        }
        return spans;
    }

    private static List<List<SpanView>> many(int n, double dbMs, int dbCalls, boolean timeout, boolean pricing) {
        List<List<SpanView>> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(checkout("t" + i, dbMs, dbCalls, timeout, pricing));
        }
        return out;
    }

    @Test
    void selfTimeAddsUpToTheRootAndClipsWorkThatOutlivesTheCaller() {
        TraceProfile p = IncidentAnalyzer.profile(checkout("t", 1, 1, true, false));
        long total = p.selfUsByService().values().stream().mapToLong(Long::longValue).sum();
        assertThat(total).isEqualTo(p.durationUs());
        // catalog ran 3.5 s, but the request only waited for it while checkout's 3 s client call was open
        assertThat(p.selfUsByService().get("catalog")).isBetween(2_990_000L, 3_000_000L);
        assertThat(p.origins()).containsExactly(new Origin("checkout", "http post", "catalog"));
    }

    @Test
    void timeoutIsTimeInCatalogAndErrorsRaisedByCheckoutCallingCatalog() {
        Aggregate baseline = IncidentAnalyzer.aggregate(many(20, 1, 1, false, false));
        Aggregate fault = IncidentAnalyzer.aggregate(many(20, 1, 1, true, false));
        Aggregate after = IncidentAnalyzer.aggregate(many(20, 1, 1, false, false));
        Finding latency = IncidentAnalyzer.latencySource(baseline, fault, after);
        assertThat(latency.service()).isEqualTo("catalog");
        assertThat(latency.fault()).isGreaterThan(2900);
        assertThat(latency.after()).isEqualTo(latency.baseline());
        Finding errors = IncidentAnalyzer.errorSource(baseline, fault, after);
        assertThat(errors.service()).isEqualTo("checkout");
        assertThat(errors.callee()).isEqualTo("catalog");
        assertThat(errors.baseline()).isZero();
        assertThat(errors.fault()).isEqualTo(1.0);
        assertThat(fault.shareOfTime().get("catalog")).isGreaterThan(0.99);
    }

    @Test
    void nPlusOneShowsAsMoreCallsOfOneQuery() {
        Aggregate baseline = IncidentAnalyzer.aggregate(many(10, 1, 1, false, false));
        Aggregate fault = IncidentAnalyzer.aggregate(many(10, 1, 20, false, false));
        Finding op = IncidentAnalyzer.operationSource(baseline, fault, Aggregate.EMPTY);
        assertThat(op.service()).isEqualTo("catalog");
        assertThat(op.operation()).isEqualTo("db select_sales_30d");
        assertThat(op.after()).isNull();
        assertThat(fault.operationCallsPerTrace().get(IncidentAnalyzer.operationKey("catalog", "db select_sales_30d")))
                .isEqualTo(20.0);
    }

    @Test
    void errorsWithoutLatencyChangeReportNoLatencySource() {
        Aggregate baseline = IncidentAnalyzer.aggregate(many(10, 1, 1, false, false));
        Aggregate fault = IncidentAnalyzer.aggregate(many(10, 1, 1, false, true));
        assertThat(IncidentAnalyzer.latencySource(baseline, fault, baseline)).isNull();
        Finding errors = IncidentAnalyzer.errorSource(baseline, fault, baseline);
        assertThat(errors.service()).isEqualTo("checkout");
        assertThat(errors.operation()).isEqualTo("http post /api/orders");
        assertThat(errors.callee()).isNull();
    }

    @Test
    void episodesAreRunsOfOneWidenedToTheSurroundingZeroSamples() {
        JsonNode labels = Fixtures.JSON.readTree("{\"scenario\":\"timeout\",\"instance\":\"catalog:8081\"}");
        List<Point> points = List.of(new Point(0, 0.0), new Point(5, 1.0), new Point(10, 1.0), new Point(15, 0.0),
                new Point(20, null), new Point(25, 1.0));
        List<Episode> episodes = IncidentAnalyzer.episodes(List.of(Map.entry(labels, points)));
        assertThat(episodes).containsExactly(new Episode("timeout", "catalog", 25, null, true),
                new Episode("timeout", "catalog", 0, 15L, false));
    }
}
