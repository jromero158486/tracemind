package dev.tracemind.gateway;

import static dev.tracemind.common.testing.TestHttp.get;
import static dev.tracemind.common.testing.TestHttp.postJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.tracemind.common.RequestIds;
import dev.tracemind.common.testing.StubHttpServer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Exercises the real gateway over HTTP against recording stubs and checks, from the exported OpenTelemetry spans,
 * that trace context and the request ID cross the service boundary and that errors are classified correctly.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.tracing.export.otlp.enabled=false",
        "management.opentelemetry.tracing.export.schedule-delay=50ms",
        "spring.http.clients.read-timeout=500ms"})
@AutoConfigureTracing
class GatewayTracePropagationTest {

    static final AttributeKey<String> REQUEST_ID = AttributeKey.stringKey(RequestIds.SPAN_TAG);
    static final StubHttpServer CATALOG = StubHttpServer.start();
    static final StubHttpServer CHECKOUT = StubHttpServer.start();

    @TestConfiguration
    static class InMemoryExport {
        @Bean
        InMemorySpanExporter inMemorySpanExporter() {
            return InMemorySpanExporter.create();
        }
    }

    @DynamicPropertySource
    static void downstream(DynamicPropertyRegistry registry) {
        registry.add("tracemind.downstream.catalog-url", CATALOG::url);
        registry.add("tracemind.downstream.checkout-url", CHECKOUT::url);
    }

    @AfterAll
    static void stop() {
        CATALOG.close();
        CHECKOUT.close();
    }

    @LocalServerPort
    int port;

    @Autowired
    InMemorySpanExporter exporter;

    @BeforeEach
    void reset() {
        CATALOG.reset();
        CHECKOUT.reset();
        exporter.reset();
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    private List<SpanData> awaitSpans(String traceId, SpanKind... kinds) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(spans(traceId))
                .extracting(SpanData::getKind).contains(kinds));
        return spans(traceId);
    }

    private List<SpanData> spans(String traceId) {
        return exporter.getFinishedSpanItems().stream().filter(s -> s.getTraceId().equals(traceId)).toList();
    }

    private static SpanData only(List<SpanData> spans, SpanKind kind) {
        List<SpanData> matching = spans.stream().filter(s -> s.getKind() == kind).toList();
        assertThat(matching).as("%s spans", kind).hasSize(1);
        return matching.get(0);
    }

    @Test
    void checkoutPropagatesTraceContextAndRequestIdDownstream() {
        CHECKOUT.reply(201, "{\"orderId\":\"o-1\",\"status\":\"CONFIRMED\"}");

        HttpResponse<String> response = postJson(url("/api/checkout"), "{\"sku\":\"LAMP-001\",\"quantity\":1}",
                RequestIds.HEADER, "gw-propagation-1");

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(response.headers().firstValue(RequestIds.HEADER)).hasValue("gw-propagation-1");
        String traceId = response.headers().firstValue(RequestIds.TRACE_ID_HEADER).orElseThrow();

        List<SpanData> spans = awaitSpans(traceId, SpanKind.SERVER, SpanKind.CLIENT);
        SpanData server = only(spans, SpanKind.SERVER);
        SpanData client = only(spans, SpanKind.CLIENT);
        assertThat(server.getAttributes().get(REQUEST_ID)).isEqualTo("gw-propagation-1");
        assertThat(client.getParentSpanId()).as("client span is a child of the server span").isEqualTo(server.getSpanId());

        StubHttpServer.RecordedRequest downstream = CHECKOUT.lastRequest();
        assertThat(downstream.header(RequestIds.HEADER)).isEqualTo("gw-propagation-1");
        assertThat(downstream.header("traceparent"))
                .as("W3C traceparent carries the trace ID, the client span as parent and the sampled flag")
                .matches("00-" + traceId + "-" + client.getSpanId() + "-0[13]");
        assertThat(CATALOG.requests()).isEmpty();
    }

    @Test
    void incomingTraceparentIsContinued() {
        String upstreamTrace = "4bf92f3577b34da6a3ce929d0e0e4736";
        HttpResponse<String> response = get(url("/api/products"),
                "traceparent", "00-" + upstreamTrace + "-00f067aa0ba902b7-01");

        assertThat(response.headers().firstValue(RequestIds.TRACE_ID_HEADER)).hasValue(upstreamTrace);
        SpanData server = only(awaitSpans(upstreamTrace, SpanKind.SERVER), SpanKind.SERVER);
        assertThat(server.getParentSpanId()).isEqualTo("00f067aa0ba902b7");
    }

    @Test
    void malformedRequestIdIsReplacedAndTheReplacementIsPropagated() {
        CATALOG.reply(200, "[]");
        HttpResponse<String> response = get(url("/api/products"), RequestIds.HEADER, "bad");

        String assigned = response.headers().firstValue(RequestIds.HEADER).orElseThrow();
        assertThat(assigned).isNotEqualTo("bad");
        assertThat(CATALOG.lastRequest().header(RequestIds.HEADER)).isEqualTo(assigned);
    }

    @Test
    void downstreamClientErrorIsPassedThroughWithoutMarkingGatewayFailed() {
        CHECKOUT.reply(404, "{\"status\":404}");

        HttpResponse<String> response = postJson(url("/api/checkout"), "{\"sku\":\"NOPE-404\",\"quantity\":1}");

        assertThat(response.statusCode()).isEqualTo(404);
        String traceId = response.headers().firstValue(RequestIds.TRACE_ID_HEADER).orElseThrow();
        SpanData server = only(awaitSpans(traceId, SpanKind.SERVER), SpanKind.SERVER);
        assertThat(server.getStatus().getStatusCode()).isNotEqualTo(StatusCode.ERROR);
    }

    @Test
    void downstreamServerErrorBecomes502AndMarksServerSpanAsError() {
        CHECKOUT.reply(500, "{\"status\":500}");

        HttpResponse<String> response = postJson(url("/api/checkout"), "{\"sku\":\"LAMP-001\",\"quantity\":1}");

        assertThat(response.statusCode()).isEqualTo(502);
        String traceId = response.headers().firstValue(RequestIds.TRACE_ID_HEADER).orElseThrow();
        List<SpanData> spans = awaitSpans(traceId, SpanKind.SERVER, SpanKind.CLIENT);
        assertThat(only(spans, SpanKind.SERVER).getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    }

    @Test
    void downstreamTimeoutBecomes504() {
        CHECKOUT.replyAfter(Duration.ofMillis(1500), 201, "{}");

        HttpResponse<String> response = postJson(url("/api/checkout"), "{\"sku\":\"LAMP-001\",\"quantity\":1}");

        assertThat(response.statusCode()).isEqualTo(504);
        String traceId = response.headers().firstValue(RequestIds.TRACE_ID_HEADER).orElseThrow();
        List<SpanData> spans = awaitSpans(traceId, SpanKind.SERVER, SpanKind.CLIENT);
        assertThat(only(spans, SpanKind.SERVER).getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    }

    @Test
    void invalidInputIsRejectedAtTheEdge() {
        assertThat(postJson(url("/api/checkout"), "{\"sku\":\"../../etc\",\"quantity\":1}").statusCode()).isEqualTo(400);
        assertThat(postJson(url("/api/checkout"), "{\"sku\":\"LAMP-001\",\"quantity\":-1}").statusCode()).isEqualTo(400);
        assertThat(get(url("/api/products/%3Cscript%3E")).statusCode()).isEqualTo(400);
        assertThat(CHECKOUT.requests()).isEmpty();
        assertThat(CATALOG.requests()).isEmpty();
    }

    @Test
    void actuatorDoesNotExposeSensitiveEndpoints() {
        assertThat(get(url("/actuator/health")).statusCode()).isEqualTo(200);
        assertThat(get(url("/actuator/prometheus")).statusCode()).isEqualTo(200);
        assertThat(get(url("/actuator/env")).statusCode()).isEqualTo(404);
        assertThat(get(url("/actuator/heapdump")).statusCode()).isEqualTo(404);
    }

    @Test
    void actuatorRequestsAreNotTraced() throws InterruptedException {
        CATALOG.reply(200, "[]");
        get(url("/actuator/health"));
        String traceId = get(url("/api/products")).headers().firstValue(RequestIds.TRACE_ID_HEADER).orElseThrow();
        awaitSpans(traceId, SpanKind.SERVER);
        assertThat(exporter.getFinishedSpanItems())
                .extracting(SpanData::getName)
                .noneMatch(name -> name.contains("actuator"));
        assertThat(exporter.getFinishedSpanItems()).filteredOn(s -> s.getKind() == SpanKind.SERVER).hasSize(1);
    }
}
