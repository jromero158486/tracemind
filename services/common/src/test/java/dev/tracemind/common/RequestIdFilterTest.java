package dev.tracemind.common;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Tracer;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestIdFilterTest {

    private final ObjectProvider<Tracer> noTracer = new StaticListableBeanFactory().getBeanProvider(Tracer.class);
    private final RequestIdFilter filter = new RequestIdFilter(noTracer);

    @Test
    void keepsValidIncomingIdAndExposesItInMdcDuringTheRequest() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/products");
        request.addHeader(RequestIds.HEADER, "client-req-42");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> seenInMdc = new AtomicReference<>();

        filter.doFilter(request, response, new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
            @Override
            protected void service(jakarta.servlet.http.HttpServletRequest req,
                    jakarta.servlet.http.HttpServletResponse res) {
                seenInMdc.set(MDC.get(RequestIds.MDC_KEY));
            }
        }));

        assertThat(response.getHeader(RequestIds.HEADER)).isEqualTo("client-req-42");
        assertThat(seenInMdc.get()).isEqualTo("client-req-42");
        assertThat(MDC.get(RequestIds.MDC_KEY)).as("MDC is cleared after the request").isNull();
    }

    @Test
    void replacesMalformedIncomingId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/products");
        request.addHeader(RequestIds.HEADER, "bad id");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        String assigned = response.getHeader(RequestIds.HEADER);
        assertThat(assigned).isNotEqualTo("bad id");
        assertThat(RequestIds.isValid(assigned)).isTrue();
    }

    @Test
    void generatesIdWhenMissing() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/products"), response, new MockFilterChain());
        assertThat(RequestIds.isValid(response.getHeader(RequestIds.HEADER))).isTrue();
    }
}
