package dev.tracemind.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

/**
 * A request through the gateway yields one trace in Jaeger containing spans from gateway,
 * checkout and catalog, linked parent-to-child across process boundaries, all tagged with the same request ID.
 */
class CrossServiceTraceIT {

    static final String COLLECTOR_IMAGE = "otel/opentelemetry-collector-contrib:0.164.0";
    static final String JAEGER_IMAGE = "jaegertracing/jaeger:2.22.0";
    static final String POSTGRES_IMAGE = "postgres:17.6-alpine";
    static final String REQUEST_ID_TAG = "app.request_id";

    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    static final JsonMapper JSON = JsonMapper.builder().build();

    static Network network;
    static GenericContainer<?> jaeger;
    static GenericContainer<?> collector;
    static PostgreSQLContainer postgres;
    static ServiceProcess catalog;
    static ServiceProcess checkout;
    static ServiceProcess gateway;

    @BeforeAll
    @SuppressWarnings("resource")
    static void startStack() throws Exception {
        network = Network.newNetwork();
        jaeger = new GenericContainer<>(DockerImageName.parse(JAEGER_IMAGE))
                .withNetwork(network).withNetworkAliases("jaeger")
                .withExposedPorts(16686)
                .waitingFor(Wait.forHttp("/").forPort(16686));
        jaeger.start();
        collector = new GenericContainer<>(DockerImageName.parse(COLLECTOR_IMAGE))
                .withNetwork(network)
                .withEnv("JAEGER_OTLP_ENDPOINT", "jaeger:4317")
                .withCopyFileToContainer(MountableFile.forHostPath(System.getProperty("tracemind.collectorConfig")),
                        "/etc/otelcol-contrib/config.yaml")
                .withCommand("--config=/etc/otelcol-contrib/config.yaml")
                .withExposedPorts(4318, 13133)
                .waitingFor(Wait.forHttp("/").forPort(13133));
        collector.start();

        postgres = new PostgreSQLContainer(DockerImageName.parse(POSTGRES_IMAGE));
        postgres.start();

        String otlp = "http://" + collector.getHost() + ":" + collector.getMappedPort(4318) + "/v1/traces";
        int catalogPort = ServiceProcess.freePort();
        int checkoutPort = ServiceProcess.freePort();
        Map<String, String> env = Map.of(
                "OTLP_TRACES_ENDPOINT", otlp,
                "TRACING_EXPORT_SCHEDULE_DELAY", "200ms",
                "CATALOG_URL", "http://127.0.0.1:" + catalogPort,
                "CHECKOUT_URL", "http://127.0.0.1:" + checkoutPort,
                "DEPLOYMENT_ENVIRONMENT", "integration-test",
                "TRACEMIND_FAULTS_ENABLED", "true",
                "DATABASE_URL", postgres.getJdbcUrl(),
                "DATABASE_USER", postgres.getUsername(),
                "DATABASE_PASSWORD", postgres.getPassword(),
                "CATALOG_SALES_HISTORY_ROWS", "20000");
        catalog = ServiceProcess.start("catalog", catalogPort, env);
        checkout = ServiceProcess.start("checkout", checkoutPort, env);
        gateway = ServiceProcess.start("gateway", ServiceProcess.freePort(), env);
        for (ServiceProcess service : List.of(catalog, checkout, gateway)) {
            service.awaitReady(Duration.ofSeconds(90));
        }
    }

    @AfterAll
    static void stopStack() {
        for (AutoCloseable c : new AutoCloseable[] {gateway, checkout, catalog, collector, jaeger, postgres, network}) {
            try {
                if (c != null) {
                    c.close();
                }
            } catch (Exception ignored) {
                // best-effort teardown
            }
        }
    }

    private static HttpResponse<String> checkout(String body, String requestId) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(URI.create(gateway.baseUrl() + "/api/checkout"))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", requestId)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JaegerTrace fetchTrace(String traceId) throws IOException, InterruptedException {
        String url = "http://" + jaeger.getHost() + ":" + jaeger.getMappedPort(16686) + "/api/traces/" + traceId;
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(url)).build(),
                HttpResponse.BodyHandlers.ofString());
        return response.statusCode() == 200 ? JaegerTrace.parse(JSON.readTree(response.body())) : new JaegerTrace(List.of());
    }

    /** Polls Jaeger until the trace has at least the expected server/client spans (export is asynchronous). */
    private static JaegerTrace awaitTrace(String traceId, int minSpans) {
        AtomicReference<JaegerTrace> trace = new AtomicReference<>();
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            trace.set(fetchTrace(traceId));
            assertThat(trace.get().spans()).hasSizeGreaterThanOrEqualTo(minSpans);
        });
        return trace.get();
    }

    @Test
    void checkoutProducesOneTraceWithLinkedSpansFromAllThreeServices() throws Exception {
        String requestId = "it-ok-" + UUID.randomUUID();
        HttpResponse<String> response = checkout("{\"sku\":\"LAMP-001\",\"quantity\":2}", requestId);

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(response.headers().firstValue("X-Request-Id")).hasValue(requestId);
        String traceId = response.headers().firstValue("X-Trace-Id").orElseThrow();

        // gateway server+client, checkout server + 2 clients, catalog 2 servers
        JaegerTrace trace = awaitTrace(traceId, 7);
        assertThat(trace.services()).containsExactlyInAnyOrder("gateway", "checkout", "catalog");

        JaegerTrace.Span gatewayServer = trace.spans("gateway", "server").get(0);
        assertThat(gatewayServer.parentSpanId()).as("gateway is the trace root").isNull();

        List<JaegerTrace.Span> checkoutServers = trace.spans("checkout", "server");
        assertThat(checkoutServers).hasSize(1);
        assertThat(trace.parentService(checkoutServers.get(0))).hasValue("gateway");
        assertThat(trace.byId(checkoutServers.get(0).parentSpanId()).orElseThrow().kind()).isEqualTo("client");

        List<JaegerTrace.Span> catalogServers = trace.spans("catalog", "server");
        assertThat(catalogServers).hasSize(2).allSatisfy(span -> assertThat(trace.parentService(span)).hasValue("checkout"));

        assertThat(trace.spans().stream().filter(s -> s.kind().equals("server")))
                .as("every server span carries the end-to-end request ID")
                .allSatisfy(s -> assertThat(s.tag(REQUEST_ID_TAG)).hasValue(requestId));
    }

    @Test
    void unknownProductErrorPropagatesAndStaysCorrelated() throws Exception {
        String requestId = "it-404-" + UUID.randomUUID();
        HttpResponse<String> response = checkout("{\"sku\":\"NOPE-404\",\"quantity\":1}", requestId);

        assertThat(response.statusCode()).isEqualTo(404);
        String traceId = response.headers().firstValue("X-Trace-Id").orElseThrow();

        // gateway server+client, checkout server+client, catalog server (no reservation call after the 404)
        JaegerTrace trace = awaitTrace(traceId, 5);
        assertThat(trace.services()).containsExactlyInAnyOrder("gateway", "checkout", "catalog");
        assertThat(trace.spans("catalog", "server")).hasSize(1);
        assertThat(trace.spans().stream().filter(s -> s.kind().equals("server")))
                .allSatisfy(s -> {
                    assertThat(s.tag(REQUEST_ID_TAG)).hasValue(requestId);
                    assertThat(s.tags()).containsValue("404");
                });
    }

    @Test
    void independentRequestsGetIndependentTraces() throws Exception {
        String a = checkout("{\"sku\":\"MUG-002\",\"quantity\":1}", "it-indep-a-" + UUID.randomUUID())
                .headers().firstValue("X-Trace-Id").orElseThrow();
        String b = checkout("{\"sku\":\"MUG-002\",\"quantity\":1}", "it-indep-b-" + UUID.randomUUID())
                .headers().firstValue("X-Trace-Id").orElseThrow();
        assertThat(a).isNotEqualTo(b);
    }

    private static HttpResponse<String> lab(String method, String path, String body)
            throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(URI.create(gateway.baseUrl() + "/api/lab/scenarios" + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void exceptionScenarioIsVisibleAsAFailedCheckoutSpanTaggedWithTheScenario() throws Exception {
        assertThat(lab("POST", "/exception", "{\"durationSeconds\":60}").statusCode()).isEqualTo(200);
        try {
            String requestId = "it-fault-" + UUID.randomUUID();
            HttpResponse<String> response = checkout("{\"sku\":\"LAMP-001\",\"quantity\":1}", requestId);
            assertThat(response.statusCode()).isEqualTo(502);
            String traceId = response.headers().firstValue("X-Trace-Id").orElseThrow();

            // gateway server+client, checkout server + product client, catalog product server; no reservation
            JaegerTrace trace = awaitTrace(traceId, 5);
            JaegerTrace.Span checkoutServer = trace.spans("checkout", "server").getFirst();
            assertThat(checkoutServer.tag("app.fault.scenario")).hasValue("exception");
            assertThat(checkoutServer.tag("otel.status_code")).hasValue("ERROR");
            assertThat(trace.spans("catalog", "server")).hasSize(1);
            assertThat(trace.spans().stream().map(JaegerTrace.Span::operation))
                    .noneMatch(op -> op.contains("/internal/") || op.contains("/api/lab/"));
        } finally {
            assertThat(lab("DELETE", "", null).statusCode()).isEqualTo(204);
        }
        assertThat(checkout("{\"sku\":\"LAMP-001\",\"quantity\":1}", "it-fixed-" + UUID.randomUUID())
                .statusCode()).isEqualTo(201);
    }

    /** Runs one file from sql/analysis exactly as scripts/analyze.py does (window set through a session setting). */
    private static List<Map<String, Object>> analysis(String name) throws Exception {
        String sql = java.nio.file.Files.readString(
                java.nio.file.Path.of(System.getProperty("tracemind.sqlDir"), name + ".sql"));
        try (java.sql.Connection c = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()); java.sql.Statement st = c.createStatement()) {
            st.execute("SET tracemind.window_minutes = 60");
            try (java.sql.ResultSet rs = st.executeQuery(sql)) {
                List<Map<String, Object>> rows = new java.util.ArrayList<>();
                java.sql.ResultSetMetaData meta = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new java.util.HashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++) {
                        row.put(meta.getColumnLabel(i), rs.getObject(i));
                    }
                    rows.add(row);
                }
                return rows;
            }
        }
    }

    @Test
    void sqlAnalysisJoinsOrdersAndSalesThroughTheTraceId() throws Exception {
        HttpResponse<String> ok = checkout("{\"sku\":\"MUG-002\",\"quantity\":1}", "it-sql-ok-" + UUID.randomUUID());
        assertThat(ok.statusCode()).isEqualTo(201);
        String okTrace = ok.headers().firstValue("X-Trace-Id").orElseThrow();

        assertThat(lab("POST", "/timeout", "{\"durationSeconds\":30}").statusCode()).isEqualTo(200);
        String timedOutTrace;
        try {
            HttpResponse<String> timedOut = checkout("{\"sku\":\"BOOK-003\",\"quantity\":1}",
                    "it-sql-timeout-" + UUID.randomUUID());
            assertThat(timedOut.statusCode()).isIn(502, 504);
            timedOutTrace = timedOut.headers().firstValue("X-Trace-Id").orElseThrow();
        } finally {
            assertThat(lab("DELETE", "", null).statusCode()).isEqualTo(204);
        }

        // Catalog commits the stalled reservation after checkout gave up; the query skips reservations younger
        // than 10 s, so wait for it to become visible.
        await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() ->
                assertThat(analysis("orphan_reservations"))
                        .anySatisfy(r -> {
                            assertThat(r).containsEntry("trace_id", timedOutTrace).containsEntry("sku", "BOOK-003");
                            assertThat(r.get("checkout_saw")).isEqualTo("CATALOG_TIMEOUT");
                        })
                        .noneSatisfy(r -> assertThat(r.get("trace_id")).isEqualTo(okTrace)));

        assertThat(analysis("slowest_orders").get(0))
                .containsEntry("trace_id", timedOutTrace).containsEntry("status", "FAILED")
                .containsEntry("jaeger_url", "http://127.0.0.1:16686/trace/" + timedOutTrace);
        assertThat(analysis("order_outcomes_per_minute"))
                .anySatisfy(r -> assertThat(((Number) r.get("failed")).longValue()).isPositive());
        assertThat(analysis("latency_percentiles_per_minute")).isNotEmpty().allSatisfy(r ->
                assertThat(((java.math.BigDecimal) r.get("p99_ms"))).isGreaterThanOrEqualTo((java.math.BigDecimal) r.get("p50_ms")));
        assertThat(analysis("top_products_30d")).hasSize(10)
                .extracting(r -> ((Number) r.get("rank")).intValue()).isSorted();
    }
}
