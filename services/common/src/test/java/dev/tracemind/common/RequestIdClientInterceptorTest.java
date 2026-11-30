package dev.tracemind.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;

class RequestIdClientInterceptorTest {

    private final RequestIdClientInterceptor interceptor = new RequestIdClientInterceptor();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void forwardsRequestIdFromMdc() throws Exception {
        MDC.put(RequestIds.MDC_KEY, "upstream-req-7");
        MockClientHttpRequest request = new MockClientHttpRequest(HttpMethod.GET, URI.create("http://catalog/api"));

        interceptor.intercept(request, new byte[0], (req, body) -> new MockClientHttpResponse());

        assertThat(request.getHeaders().getFirst(RequestIds.HEADER)).isEqualTo("upstream-req-7");
    }

    @Test
    void doesNotForwardWhenNoValidIdIsInScope() throws Exception {
        MDC.put(RequestIds.MDC_KEY, "x");
        MockClientHttpRequest request = new MockClientHttpRequest(HttpMethod.GET, URI.create("http://catalog/api"));

        interceptor.intercept(request, new byte[0], (req, body) -> new MockClientHttpResponse());

        assertThat(request.getHeaders().containsHeader(RequestIds.HEADER)).isFalse();
    }
}
