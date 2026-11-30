package dev.tracemind.catalog;

import static dev.tracemind.common.testing.TestHttp.get;
import static dev.tracemind.common.testing.TestHttp.json;
import static dev.tracemind.common.testing.TestHttp.postJson;
import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.common.RequestIds;
import dev.tracemind.common.testing.TestHttp;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.flyway.placeholders.initial_stock=5", "spring.flyway.placeholders.sales_history_rows=20000",
        "management.tracing.export.enabled=false"})
class CatalogApiTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(CatalogPostgres.IMAGE);

    @LocalServerPort
    int port;

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    @Test
    void listsSeededProductsAndEchoesRequestId() {
        HttpResponse<String> response = get(url("/api/products"), RequestIds.HEADER, "catalog-test-1");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).size()).isEqualTo(50);
        assertThat(json(response).get(0).get("unitsSold30d").asLong()).isPositive();
        assertThat(response.headers().firstValue(RequestIds.HEADER)).hasValue("catalog-test-1");
    }

    @Test
    void pageSizeIsBounded() {
        assertThat(json(get(url("/api/products?limit=200"))).size()).isEqualTo(200);
        assertThat(get(url("/api/products?limit=0")).statusCode()).isEqualTo(400);
        assertThat(get(url("/api/products?limit=201")).statusCode()).isEqualTo(400);
    }

    @Test
    void faultSwitchIsDisabledByDefault() {
        assertThat(TestHttp.putJson(url("/internal/faults/slow-query"), "{\"durationSeconds\":30}").statusCode())
                .isEqualTo(403);
    }

    @Test
    void unknownSkuIs404AndMalformedSkuIs400() {
        assertThat(get(url("/api/products/NOPE-404")).statusCode()).isEqualTo(404);
        assertThat(get(url("/api/products/lower;case")).statusCode()).isEqualTo(400);
    }

    @Test
    void reservationDecrementsStockAndRejectsOverdraw() {
        HttpResponse<String> first = postJson(url("/api/products/MUG-002/reservations"), "{\"quantity\":3}");
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(json(first).get("remainingStock").asInt()).isEqualTo(2);

        assertThat(postJson(url("/api/products/MUG-002/reservations"), "{\"quantity\":3}").statusCode())
                .isEqualTo(409);
        assertThat(json(get(url("/api/products/MUG-002"))).get("stock").asInt()).isEqualTo(2);
    }

    @Test
    void reservationQuantityIsBounded() {
        assertThat(postJson(url("/api/products/LAMP-001/reservations"), "{\"quantity\":0}").statusCode()).isEqualTo(400);
        assertThat(postJson(url("/api/products/LAMP-001/reservations"), "{\"quantity\":11}").statusCode()).isEqualTo(400);
        assertThat(postJson(url("/api/products/LAMP-001/reservations"), "not json").statusCode()).isEqualTo(400);
    }
}
