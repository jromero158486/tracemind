package dev.tracemind.console;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.console.StubUpstream.Recorded;
import dev.tracemind.console.StubUpstream.Reply;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/** Real HTTP end to end: client → console-api → stub Jaeger/Prometheus serving captured real responses. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "tracemind.console.upstream-timeout=1s")
class ConsoleApiTest {

    private static final String UP = """
            {"status":"success","data":{"resultType":"vector","result":[
             {"metric":{"job":"services","instance":"gateway:8080"},"value":[1793623000,"1"]},
             {"metric":{"job":"services","instance":"catalog:8081"},"value":[1793623000,"0"]}]}}""";
    private static final String MATRIX = """
            {"status":"success","data":{"resultType":"matrix","result":[
             {"metric":{"service_name":"gateway"},"values":[[1793623000,"1.5"],[1793623005,"NaN"],[1793623010.5,"2"]]}]}}""";

    static final StubUpstream JAEGER = new StubUpstream(ConsoleApiTest::jaeger);
    static final StubUpstream PROMETHEUS = new StubUpstream(ConsoleApiTest::prometheus);
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) {
        registry.add("tracemind.console.jaeger-url", JAEGER::url);
        registry.add("tracemind.console.prometheus-url", PROMETHEUS::url);
    }

    @LocalServerPort
    int port;

    static Reply jaeger(Recorded r) {
        if (r.path().equals("/api/v3/services")) {
            return Reply.ok("{\"services\":[\"gateway\",\"jaeger\",\"catalog\",\"checkout\"]}");
        }
        if (r.path().equals("/api/v3/traces")) {
            return Reply.ok(Fixtures.searchResponse());
        }
        if (r.path().equals("/api/v3/traces/" + Fixtures.CHECKOUT_TRACE)) {
            return Reply.ok(Fixtures.text("jaeger-v3-checkout-trace.json"));
        }
        return new Reply(404, "{\"error\":{\"httpCode\":404,\"message\":\"No traces found\"}}", 0);
    }

    static Reply prometheus(Recorded r) {
        return Reply.ok(r.path().equals("/api/v1/query") ? UP : MATRIX);
    }

    @AfterEach
    void reset() {
        JAEGER.handler = ConsoleApiTest::jaeger;
        PROMETHEUS.handler = ConsoleApiTest::prometheus;
        JAEGER.requests.clear();
        PROMETHEUS.requests.clear();
    }

    private HttpResponse<String> get(String path) {
        return send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET());
    }

    private static HttpResponse<String> send(HttpRequest.Builder builder) {
        try {
            return HTTP.send(builder.timeout(Duration.ofSeconds(15)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static JsonNode json(HttpResponse<String> response) {
        return Fixtures.JSON.readTree(response.body());
    }

    @Test
    void servicesExcludeJaegerItselfAndAreSorted() {
        JsonNode body = json(get("/api/v1/services"));
        assertThat(body.path("services").toString()).isEqualTo("[\"catalog\",\"checkout\",\"gateway\"]");
    }

    @Test
    void traceListSearchesEachServiceMergesAndFiltersErrors() {
        HttpResponse<String> response = get("/api/v1/traces?limit=20");
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode traces = json(response).path("traces");
        assertThat(traces.size()).isEqualTo(2);
        assertThat(traces.get(0).path("startUs").asLong()).isGreaterThan(traces.get(1).path("startUs").asLong());
        assertThat(JAEGER.requests).filteredOn(r -> r.path().equals("/api/v3/traces"))
                .extracting(Recorded::query)
                .allMatch(q -> q.contains("query.num_traces=20"))
                .anyMatch(q -> q.contains("query.service_name=gateway"))
                .anyMatch(q -> q.contains("query.service_name=checkout"))
                .anyMatch(q -> q.contains("query.service_name=catalog"))
                .noneMatch(q -> q.contains("query.service_name=jaeger"));

        JsonNode errorsOnly = json(get("/api/v1/traces?errorsOnly=true")).path("traces");
        assertThat(errorsOnly.size()).isEqualTo(1);
        assertThat(errorsOnly.get(0).path("traceId").asString()).isEqualTo(Fixtures.UNKNOWN_SKU_TRACE);
        assertThat(errorsOnly.get(0).path("httpStatus").asInt()).isEqualTo(404);
    }

    @Test
    void serviceFilterOnlyQueriesSelectedServices() {
        get("/api/v1/traces?services=catalog");
        assertThat(JAEGER.requests).filteredOn(r -> r.path().equals("/api/v3/traces"))
                .singleElement().satisfies(r -> assertThat(r.query()).contains("query.service_name=catalog"));
    }

    @Test
    void errorSearchFindsOlderErrorsBeforeLimitingAndKeepsCrossServiceMatches() {
        JAEGER.handler = r -> {
            if (!r.path().equals("/api/v3/traces")) return jaeger(r);
            boolean errors = r.query().contains("query.attributes={\"error\":\"true\"}");
            boolean checkout = r.query().contains("query.service_name=checkout");
            return Reply.ok(Fixtures.text(errors && checkout
                    ? "jaeger-v3-unknown-sku-trace.json" : "jaeger-v3-checkout-trace.json"));
        };
        JsonNode traces = json(get("/api/v1/traces?services=catalog&errorsOnly=true&limit=1")).path("traces");
        assertThat(traces.size()).isEqualTo(1);
        assertThat(traces.get(0).path("traceId").asString()).isEqualTo(Fixtures.UNKNOWN_SKU_TRACE);
        assertThat(JAEGER.requests).filteredOn(r -> r.path().equals("/api/v3/traces"))
                .extracting(Recorded::query)
                .allMatch(q -> q.contains("query.attributes={\"error\":\"true\"}"));
    }

    @Test
    void incidentWithoutTrafficReturnsNullQuantilesInsteadOfFailing() {
        PROMETHEUS.handler = r -> Reply.ok("""
                {"status":"success","data":{"resultType":"vector","result":[
                {"metric":{"service_name":"catalog"},"value":[1793623000,"%s"]}]}}
                """.formatted(r.formValue("query").contains("histogram_quantile") ? "NaN" : "0"));
        long end = System.currentTimeMillis() - 60_000;
        HttpResponse<String> response = get("/api/v1/incidents/analysis?scenario=slow-query&start="
                + (end - 5_000) + "&end=" + end);
        assertThat(response.statusCode()).isEqualTo(200);
        for (JsonNode phase : json(response).path("phases")) {
            JsonNode service = phase.path("services").get(0);
            assertThat(service.path("p95Ms").isNull()).isTrue();
            assertThat(service.path("errorRatio").isNull()).isTrue();
        }
    }

    @Test
    void shortIncidentQueriesStayInsideEachPhaseAndPreserveMilliseconds() {
        long end = Instant.now().getEpochSecond() * 1000 - 60_000 + 250;
        JsonNode body = json(get("/api/v1/incidents/analysis?scenario=slow-query&start="
                + (end - 5_250) + "&end=" + end));
        assertThat(body.path("phases").size()).isEqualTo(3);
        for (JsonNode phase : body.path("phases")) {
            assertThat(phase.path("window").path("end").asLong()
                    - phase.path("window").path("start").asLong()).isEqualTo(5_250);
        }
        assertThat(PROMETHEUS.requests)
                .filteredOn(r -> r.formValue("query").contains("increase("))
                .hasSize(15)
                .allSatisfy(r -> assertThat(r.formValue("query")).contains("[5250ms]"));
        assertThat(PROMETHEUS.requests).anySatisfy(r -> {
            assertThat(r.formValue("query")).contains("increase(");
            assertThat(r.formValue("time")).isEqualTo(java.math.BigDecimal.valueOf(end, 3).toPlainString());
        });
    }

    @Test
    void afterPhaseHasAnEmptyWindowUntilItStarts() {
        long end = System.currentTimeMillis();
        JsonNode body = json(get("/api/v1/incidents/analysis?scenario=slow-query&start="
                + (end - 5_000) + "&end=" + end));
        JsonNode after = body.path("phases").get(2);
        assertThat(after.path("complete").asBoolean()).isFalse();
        assertThat(after.path("window").path("start").asLong())
                .isEqualTo(after.path("window").path("end").asLong());
        assertThat(after.path("services").isEmpty()).isTrue();
        assertThat(PROMETHEUS.requests).hasSize(11);
    }

    @Test
    void traceLookupNormalizesIdAndReturnsHierarchy() {
        HttpResponse<String> response = get("/api/v1/traces/" + Fixtures.CHECKOUT_TRACE.toUpperCase());
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = json(response);
        assertThat(body.path("services").toString()).isEqualTo("[\"gateway\",\"checkout\",\"catalog\"]");
        assertThat(body.path("warnings").isEmpty()).isTrue();
        assertThat(body.path("spans").get(0).path("parentSpanId").isNull()).isTrue();
    }

    @Test
    void unknownTraceIs404AndMalformedIdIs400WithoutUpstreamCall() {
        HttpResponse<String> missing = get("/api/v1/traces/0123456789abcdef0123456789abcdef");
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(json(missing).path("error").asString()).isEqualTo("trace_not_found");

        JAEGER.requests.clear();
        HttpResponse<String> bad = get("/api/v1/traces/not-a-trace-id");
        assertThat(bad.statusCode()).isEqualTo(400);
        assertThat(json(bad).path("error").asString()).isEqualTo("invalid_parameter");
        assertThat(JAEGER.requests).isEmpty();
    }

    @Test
    void topologyIsDerivedFromTraceSpans() {
        JsonNode body = json(get("/api/v1/topology"));
        assertThat(body.path("sampledTraces").asInt()).isEqualTo(2);
        List<String> edges = new ArrayList<>();
        body.path("edges").forEach(e -> edges.add(e.path("source").asString() + "->" + e.path("target").asString()
                + ":" + e.path("calls").asInt() + "/" + e.path("errors").asInt()));
        assertThat(edges).containsExactlyInAnyOrder("checkout->catalog:3/1", "gateway->checkout:2/1");
    }

    @Test
    void metricsRunFixedTemplatesAndMapNaNToNull() {
        HttpResponse<String> response = get("/api/v1/metrics?services=gateway");
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = json(response);
        assertThat(body.path("queries").size()).isEqualTo(5);
        assertThat(PROMETHEUS.requests).hasSize(5).allSatisfy(r -> {
            assertThat(r.method()).isEqualTo("POST");
            assertThat(r.formValue("query")).contains("service_name=~\"gateway\"");
            assertThat(r.formValue("step")).isEqualTo("10s");
        });
        JsonNode p95 = body.path("services").path("gateway").path("p95");
        assertThat(p95.size()).isEqualTo(3);
        assertThat(p95.get(1).path("v").isNull()).isTrue();
        assertThat(p95.get(2).path("t").asLong()).isEqualTo(1793623010500L);
        assertThat(body.path("latestSampleAt").asLong()).isEqualTo(1793623010500L);
        assertThat(body.path("rateWindow").asString()).isEqualTo("30s");
    }

    @Test
    void invalidParametersAreRejectedBeforeAnyUpstreamCall() {
        for (String path : List.of("/api/v1/metrics?services=gateway%22%7D", "/api/v1/metrics?start=abc",
                "/api/v1/traces?limit=100000", "/api/v1/topology?start=1793623000000&end=1793622000000")) {
            HttpResponse<String> response = get(path);
            assertThat(response.statusCode()).as(path).isEqualTo(400);
            assertThat(json(response).path("error").asString()).as(path + " " + response.body())
                    .isEqualTo("invalid_parameter");
        }
        assertThat(PROMETHEUS.requests).isEmpty();
    }

    @Test
    void upstreamFailureIs502AndTimeoutIs504WithoutLeakingInternals() {
        JAEGER.handler = r -> new Reply(500, "{\"secret\":\"internal\"}", 0);
        HttpResponse<String> failed = get("/api/v1/services");
        assertThat(failed.statusCode()).isEqualTo(502);
        assertThat(json(failed).path("error").asString()).isEqualTo("upstream_error");
        assertThat(json(failed).path("upstream").asString()).isEqualTo("Jaeger");
        assertThat(failed.body()).doesNotContain("127.0.0.1").doesNotContain("internal");

        PROMETHEUS.handler = r -> new Reply(200, MATRIX, 2_000);
        HttpResponse<String> slow = get("/api/v1/metrics");
        assertThat(slow.statusCode()).isEqualTo(504);
        assertThat(json(slow).path("error").asString()).isEqualTo("upstream_timeout");
    }

    @Test
    void statusReportsEachUpstreamIndependently() {
        JAEGER.handler = r -> new Reply(503, "{}", 0);
        JsonNode body = json(get("/api/v1/status"));
        assertThat(body.path("jaeger").path("up").asBoolean()).isFalse();
        assertThat(body.path("prometheus").path("up").asBoolean()).isTrue();
        assertThat(body.path("scrapeTargets").path("services/gateway:8080").asString()).isEqualTo("up");
        assertThat(body.path("scrapeTargets").path("services/catalog:8081").asString()).isEqualTo("down");
    }

    @Test
    void readOnlyHardenedSurface() {
        HttpResponse<String> response = get("/api/v1/services");
        assertThat(response.headers().firstValue("Content-Security-Policy")).hasValue(
                "default-src 'none'; frame-ancestors 'none'");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");

        HttpResponse<String> post = send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                + "/api/v1/traces")).POST(HttpRequest.BodyPublishers.ofString("{}")));
        assertThat(post.statusCode()).isEqualTo(405);
        assertThat(get("/actuator/health").statusCode()).isEqualTo(200);
        assertThat(get("/actuator/env").statusCode()).isEqualTo(404);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }
}
