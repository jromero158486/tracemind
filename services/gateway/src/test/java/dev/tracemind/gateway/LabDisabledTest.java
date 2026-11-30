package dev.tracemind.gateway;

import static dev.tracemind.common.testing.TestHttp.get;
import static dev.tracemind.common.testing.TestHttp.postJson;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.tracing.export.enabled=false")
class LabDisabledTest {

    @LocalServerPort
    int port;

    @Test
    void labIsOffUnlessExplicitlyEnabled() {
        assertThat(get("http://127.0.0.1:" + port + "/api/lab/scenarios").statusCode()).isEqualTo(404);
        assertThat(postJson("http://127.0.0.1:" + port + "/api/lab/scenarios/timeout", "{\"durationSeconds\":60}")
                .statusCode()).isEqualTo(404);
    }
}
