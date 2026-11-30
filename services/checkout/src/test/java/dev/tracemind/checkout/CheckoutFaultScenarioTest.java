package dev.tracemind.checkout;

import static dev.tracemind.common.testing.TestHttp.json;
import static dev.tracemind.common.testing.TestHttp.postJson;
import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.common.faults.FaultRegistry;
import dev.tracemind.common.testing.StubHttpServer;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"management.tracing.export.enabled=false", "tracemind.faults.enabled=true"})
class CheckoutFaultScenarioTest {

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
    FaultRegistry faults;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void stub() {
        CATALOG.reset();
        CATALOG.reply("/api/products/LAMP-001/reservations", 200, "{\"sku\":\"LAMP-001\",\"reserved\":2,\"remainingStock\":8}");
        CATALOG.reply("/api/products/LAMP-001", 200, "{\"sku\":\"LAMP-001\",\"name\":\"Lamp\",\"priceCents\":2999,\"stock\":10}");
        CATALOG.reply("/api/products/CHAIR-005/reservations", 200, "{\"sku\":\"CHAIR-005\",\"reserved\":2,\"remainingStock\":8}");
        CATALOG.reply("/api/products/CHAIR-005", 200, "{\"sku\":\"CHAIR-005\",\"name\":\"Chair\",\"priceCents\":18900,\"stock\":10}");
    }

    @AfterEach
    void off() {
        faults.deactivate(CheckoutFaults.EXCEPTION);
    }

    private HttpResponse<String> order(String sku) {
        return postJson("http://127.0.0.1:" + port + "/api/orders", "{\"sku\":\"" + sku + "\",\"quantity\":2}");
    }

    private long reservations() {
        return CATALOG.requests().stream().filter(r -> r.path().endsWith("/reservations")).count();
    }

    @Test
    void exceptionScenarioFailsAffectedOrdersBeforeAnyStockIsReserved() {
        faults.activate(CheckoutFaults.EXCEPTION, Duration.ofSeconds(30));

        HttpResponse<String> failed = order("LAMP-001");
        assertThat(failed.statusCode()).isEqualTo(500);
        assertThat(failed.body()).doesNotContain("ArithmeticException").doesNotContain("at dev.tracemind");
        assertThat(reservations()).isZero();
        assertThat(jdbc.sql("SELECT failure_reason, http_status FROM checkout.orders WHERE trace_id IS NOT NULL"
                + " AND status = 'FAILED' AND sku = 'LAMP-001'").query().listOfRows())
                .containsExactly(java.util.Map.of("failure_reason", "PRICING_ERROR", "http_status", 500));

        HttpResponse<String> divisible = order("CHAIR-005");
        assertThat(divisible.statusCode()).isEqualTo(201);
        assertThat(json(divisible).get("totalCents").asLong()).isEqualTo(25200);
    }

    @Test
    void ordersArePricedNormallyOnceTheScenarioIsOff() {
        faults.activate(CheckoutFaults.EXCEPTION, Duration.ofSeconds(30));
        faults.deactivate(CheckoutFaults.EXCEPTION);

        HttpResponse<String> response = order("LAMP-001");
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(json(response).get("totalCents").asLong()).isEqualTo(5998);
        assertThat(reservations()).isEqualTo(1);
    }
}
