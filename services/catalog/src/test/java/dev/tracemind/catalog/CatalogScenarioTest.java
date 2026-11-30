package dev.tracemind.catalog;

import static dev.tracemind.common.testing.TestHttp.get;
import static dev.tracemind.common.testing.TestHttp.json;
import static dev.tracemind.common.testing.TestHttp.postJson;
import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.common.faults.FaultRegistry;
import dev.tracemind.common.testing.TestHttp;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Each catalog failure scenario against a real PostgreSQL with the full seeded sales history. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.tracing.export.enabled=false", "tracemind.faults.enabled=true",
        "tracemind.faults.timeout-delay=300ms", "tracemind.faults.pool-hold=500ms",
        "spring.datasource.hikari.maximum-pool-size=2", "spring.datasource.hikari.connection-timeout=250"})
class CatalogScenarioTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(CatalogPostgres.IMAGE);

    @LocalServerPort
    int port;

    @Autowired
    FaultRegistry faults;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MeterRegistry meters;

    @AfterEach
    void off() {
        CatalogFaults.SCENARIOS.forEach(s -> faults.deactivate(s.name()));
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    private String plan(String sql) {
        return String.join("\n", jdbc.sql("EXPLAIN " + sql).param("sku", "LAMP-001").query(String.class).list());
    }

    private long queries(String name) {
        return meters.find("tracemind.db.query").tag("db.query", name).timers().stream().mapToLong(Timer::count).sum();
    }

    @Test
    void slowQueryReturnsTheSameDataButCannotUseTheIndex() {
        assertThat(plan(ProductRepository.SALES_SQL)).contains("sales_sku_sold_at_idx").doesNotContain("Seq Scan");
        assertThat(plan(ProductRepository.SALES_SQL_NON_SARGABLE)).contains("Seq Scan on sales");

        long before = json(get(url("/api/products/LAMP-001"))).get("unitsSold30d").asLong();
        faults.activate(CatalogFaults.SLOW_QUERY, Duration.ofSeconds(30));
        long during = json(get(url("/api/products/LAMP-001"))).get("unitsSold30d").asLong();
        assertThat(during).isEqualTo(before).isPositive();
        assertThat(queries("select_sales_30d_non_sargable")).isPositive();
    }

    @Test
    void nPlusOneIssuesOneSalesQueryPerProduct() {
        long batched = queries("select_page_sales");
        long single = queries("select_sales_30d");
        String fixed = get(url("/api/products?limit=20")).body();
        assertThat(queries("select_page_sales") - batched).isEqualTo(1);
        assertThat(queries("select_sales_30d") - single).isZero();

        faults.activate(CatalogFaults.N_PLUS_ONE, Duration.ofSeconds(30));
        String faulty = get(url("/api/products?limit=20")).body();
        assertThat(queries("select_sales_30d") - single).isEqualTo(20);
        assertThat(faulty).isEqualTo(fixed);
    }

    @Test
    void timeoutScenarioDelaysReservations() {
        faults.activate(CatalogFaults.TIMEOUT, Duration.ofSeconds(30));
        long start = System.nanoTime();
        HttpResponse<String> response = postJson(url("/api/products/MUG-002/reservations"), "{\"quantity\":1}");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(300));
    }

    @Test
    void poolExhaustionTurnsConcurrentReservationsInto503sAndRecovers() throws Exception {
        faults.activate(CatalogFaults.POOL_EXHAUSTION, Duration.ofSeconds(30));
        assertThat(statuses(8)).contains(503);
        assertThat(json(get(url("/actuator/health"))).get("status").asString()).isNotEmpty();

        faults.deactivate(CatalogFaults.POOL_EXHAUSTION);
        assertThat(statuses(8)).containsOnly(200);
    }

    private List<Integer> statuses(int concurrent) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(concurrent)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < concurrent; i++) {
                results.add(pool.submit(() -> postJson(url("/api/products/BOOK-003/reservations"),
                        "{\"quantity\":1}").statusCode()));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : results) {
                statuses.add(result.get());
            }
            return statuses;
        }
    }

    @Test
    void internalFaultApiValidatesAndReportsGroundTruth() {
        assertThat(TestHttp.putJson(url("/internal/faults/slow-query"), "{\"durationSeconds\":3}").statusCode())
                .isEqualTo(400);
        assertThat(TestHttp.putJson(url("/internal/faults/drop-tables"), "{\"durationSeconds\":30}").statusCode())
                .isEqualTo(404);
        assertThat(TestHttp.putJson(url("/internal/faults/slow-query"), "{\"durationSeconds\":30}").statusCode())
                .isEqualTo(200);
        var view = json(get(url("/internal/faults")));
        assertThat(view.get("enabled").asBoolean()).isTrue();
        assertThat(view.get("scenarios").get(0).get("active").asBoolean()).isTrue();
        assertThat(meters.get("tracemind.fault.active").tag("scenario", "slow-query").gauge().value()).isEqualTo(1.0);
        assertThat(TestHttp.delete(url("/internal/faults/slow-query")).statusCode()).isEqualTo(204);
        assertThat(json(get(url("/internal/faults"))).get("history").get(0).get("endReason").asString())
                .isEqualTo("deactivated");
    }
}
