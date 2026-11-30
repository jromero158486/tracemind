package dev.tracemind.gateway;

import static dev.tracemind.common.testing.TestHttp.get;
import static dev.tracemind.common.testing.TestHttp.json;
import static dev.tracemind.common.testing.TestHttp.postJson;
import static org.assertj.core.api.Assertions.assertThat;

import dev.tracemind.common.testing.StubHttpServer;
import dev.tracemind.common.testing.TestHttp;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"management.tracing.export.enabled=false", "tracemind.faults.enabled=true"})
class LabControllerTest {

    static final StubHttpServer CATALOG = StubHttpServer.start();
    static final StubHttpServer CHECKOUT = StubHttpServer.start();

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

    @BeforeEach
    void reset() {
        CATALOG.reset();
        CHECKOUT.reset();
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    @Test
    void activationIsRoutedToTheOwningService() {
        CATALOG.reply(200, "{\"scenario\":\"timeout\",\"active\":true}");
        CHECKOUT.reply(200, "{\"scenario\":\"exception\",\"active\":true}");

        var timeout = postJson(url("/api/lab/scenarios/timeout"), "{\"durationSeconds\":60}");
        assertThat(timeout.statusCode()).isEqualTo(200);
        assertThat(json(timeout).get("service").asString()).isEqualTo("catalog");
        assertThat(CATALOG.requests()).singleElement().satisfies(r -> {
            assertThat(r.method()).isEqualTo("PUT");
            assertThat(r.path()).isEqualTo("/internal/faults/timeout");
            assertThat(r.body()).contains("\"durationSeconds\":60");
        });

        assertThat(postJson(url("/api/lab/scenarios/exception"), "{\"durationSeconds\":60}").statusCode())
                .isEqualTo(200);
        assertThat(CHECKOUT.requests()).singleElement()
                .satisfies(r -> assertThat(r.path()).isEqualTo("/internal/faults/exception"));
    }

    @Test
    void invalidRequestsNeverReachDownstream() {
        assertThat(postJson(url("/api/lab/scenarios/drop-tables"), "{\"durationSeconds\":60}").statusCode())
                .isEqualTo(404);
        assertThat(postJson(url("/api/lab/scenarios/timeout"), "{\"durationSeconds\":1}").statusCode()).isEqualTo(400);
        assertThat(postJson(url("/api/lab/scenarios/timeout"), "{\"durationSeconds\":601}").statusCode())
                .isEqualTo(400);
        assertThat(postJson(url("/api/lab/scenarios/timeout"), "{}").statusCode()).isEqualTo(400);
        assertThat(postJson(url("/api/lab/scenarios/BAD;name"), "{\"durationSeconds\":60}").statusCode())
                .isEqualTo(400);
        assertThat(CATALOG.requests()).isEmpty();
        assertThat(CHECKOUT.requests()).isEmpty();
    }

    @Test
    void listMergesScenariosFromAllServices() {
        CATALOG.reply(200, "{\"enabled\":true,\"scenarios\":[{\"scenario\":\"slow-query\",\"active\":false}],"
                + "\"history\":[{\"scenario\":\"slow-query\",\"startedAt\":\"2026-11-12T10:00:00Z\"}]}");
        CHECKOUT.reply(200, "{\"enabled\":true,\"scenarios\":[{\"scenario\":\"exception\",\"active\":true}],"
                + "\"history\":[{\"scenario\":\"exception\",\"startedAt\":\"2026-11-12T11:00:00Z\"}]}");

        var view = json(get(url("/api/lab/scenarios")));
        assertThat(view.get("scenarios").size()).isEqualTo(2);
        assertThat(view.get("scenarios").get(1).get("service").asString()).isEqualTo("checkout");
        assertThat(view.get("history").get(0).get("scenario").asString()).isEqualTo("exception");
    }

    @Test
    void deactivateAndResetUseDelete() {
        CATALOG.reply(204, "");
        CHECKOUT.reply(204, "");
        assertThat(TestHttp.delete(url("/api/lab/scenarios/slow-query")).statusCode()).isEqualTo(204);
        assertThat(TestHttp.delete(url("/api/lab/scenarios")).statusCode()).isEqualTo(204);
        assertThat(CATALOG.requests()).extracting(StubHttpServer.RecordedRequest::method).containsOnly("DELETE")
                .hasSize(5);
        assertThat(CHECKOUT.requests()).hasSize(1);
    }
}
