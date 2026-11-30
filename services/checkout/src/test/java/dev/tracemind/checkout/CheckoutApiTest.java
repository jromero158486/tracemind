package dev.tracemind.checkout;

import static dev.tracemind.common.testing.TestHttp.json;
import static dev.tracemind.common.testing.TestHttp.postJson;
import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.common.RequestIds;
import dev.tracemind.common.testing.StubHttpServer;
import dev.tracemind.common.testing.TestHttp;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.tracing.export.otlp.enabled=false")
@AutoConfigureTracing
class CheckoutApiTest {

    static final StubHttpServer CATALOG = StubHttpServer.start();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.6-alpine");

    @DynamicPropertySource
    static void downstream(DynamicPropertyRegistry registry) {
        registry.add("tracemind.downstream.catalog-url", CATALOG::url);
    }

    @AfterAll
    static void stop() {
        CATALOG.close();
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void resetStub() {
        CATALOG.reset();
    }

    private HttpResponse<String> placeOrder(String body, String requestId) {
        return postJson("http://127.0.0.1:" + port + "/api/orders", body, RequestIds.HEADER, requestId);
    }

    @Test
    void placesOrderUsingCatalogPriceAndForwardsContext() {
        CATALOG.reply("/api/products/LAMP-001/reservations", 200,
                "{\"sku\":\"LAMP-001\",\"reserved\":2,\"remainingStock\":8}");
        CATALOG.reply("/api/products/LAMP-001", 200,
                "{\"sku\":\"LAMP-001\",\"name\":\"Desk lamp (demo)\",\"priceCents\":2999,\"stock\":10}");

        HttpResponse<String> response = placeOrder("{\"sku\":\"LAMP-001\",\"quantity\":2}", "checkout-test-1");

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode order = json(response);
        assertThat(order.get("totalCents").asLong()).isEqualTo(5998);
        assertThat(order.get("status").asString()).isEqualTo("CONFIRMED");

        String traceId = response.headers().firstValue(RequestIds.TRACE_ID_HEADER).orElseThrow();
        assertThat(CATALOG.requests()).hasSize(2).allSatisfy(r -> {
            assertThat(r.header(RequestIds.HEADER)).isEqualTo("checkout-test-1");
            assertThat(r.header("traceparent")).startsWith("00-" + traceId + "-");
        });
    }

    private Map<String, Object> storedOrder(String requestId) {
        return jdbc.sql("SELECT * FROM checkout.orders WHERE request_id = :r").param("r", requestId).query().singleRow();
    }

    @Test
    void everyAttemptIsStoredWithOutcomeLatencyAndTraceId() {
        CATALOG.reply("/api/products/LAMP-001/reservations", 200,
                "{\"sku\":\"LAMP-001\",\"reserved\":1,\"remainingStock\":8}");
        CATALOG.reply("/api/products/LAMP-001", 200,
                "{\"sku\":\"LAMP-001\",\"name\":\"Desk lamp (demo)\",\"priceCents\":2999,\"stock\":10}");
        HttpResponse<String> ok = placeOrder("{\"sku\":\"LAMP-001\",\"quantity\":1}", "checkout-store-ok");
        assertThat(ok.statusCode()).isEqualTo(201);

        Map<String, Object> confirmed = storedOrder("checkout-store-ok");
        assertThat(confirmed).containsEntry("status", "CONFIRMED").containsEntry("total_cents", 2999L)
                .containsEntry("http_status", 201)
                .containsEntry("trace_id", ok.headers().firstValue(RequestIds.TRACE_ID_HEADER).orElseThrow());
        assertThat(confirmed.get("failure_reason")).isNull();
        assertThat(((java.math.BigDecimal) confirmed.get("latency_ms")).signum()).isPositive();

        String orderId = json(ok).get("orderId").asString();
        assertThat(TestHttp.get("http://127.0.0.1:" + port + "/api/orders/" + orderId).statusCode()).isEqualTo(200);

        CATALOG.reset();
        CATALOG.reply(404, "{\"status\":404}");
        HttpResponse<String> missing = placeOrder("{\"sku\":\"NOPE-404\",\"quantity\":1}", "checkout-store-404");
        assertThat(missing.statusCode()).isEqualTo(404);
        Map<String, Object> failed = storedOrder("checkout-store-404");
        assertThat(failed).containsEntry("status", "FAILED").containsEntry("failure_reason", "UNKNOWN_SKU")
                .containsEntry("http_status", 404)
                .containsEntry("trace_id", missing.headers().firstValue(RequestIds.TRACE_ID_HEADER).orElseThrow());
        assertThat(failed.get("total_cents")).isNull();
    }

    @Test
    void catalogNotFoundAndConflictArePassedThrough() {
        CATALOG.reply(404, "{\"status\":404}");
        assertThat(placeOrder("{\"sku\":\"NOPE-404\",\"quantity\":1}", "checkout-test-2").statusCode()).isEqualTo(404);

        CATALOG.reset();
        CATALOG.reply("/api/products/MUG-002/reservations", 409, "{\"status\":409}");
        CATALOG.reply("/api/products/MUG-002", 200,
                "{\"sku\":\"MUG-002\",\"name\":\"Mug\",\"priceCents\":1250,\"stock\":0}");
        assertThat(placeOrder("{\"sku\":\"MUG-002\",\"quantity\":1}", "checkout-test-3").statusCode()).isEqualTo(409);
    }

    @Test
    void invalidOrderIsRejectedBeforeCallingCatalog() {
        assertThat(placeOrder("{\"sku\":\"LAMP-001\",\"quantity\":99}", "checkout-test-4").statusCode()).isEqualTo(400);
        assertThat(placeOrder("{\"quantity\":1}", "checkout-test-5").statusCode()).isEqualTo(400);
        assertThat(CATALOG.requests()).isEmpty();
    }
}
