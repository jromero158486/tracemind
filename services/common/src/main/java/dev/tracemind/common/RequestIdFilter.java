package dev.tracemind.common;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Accepts or assigns an {@code X-Request-Id}, exposes it in the MDC, tags the current server span with it and echoes it
 * (plus the trace ID) on the response. Must run after Spring's server observation filter so a span is in scope.
 */
public class RequestIdFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestIdFilter.class);

    private final ObjectProvider<Tracer> tracer;

    public RequestIdFilter(ObjectProvider<Tracer> tracer) {
        this.tracer = tracer;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader(RequestIds.HEADER);
        String requestId = RequestIds.acceptOrGenerate(incoming);
        if (incoming != null && !incoming.equals(requestId)) {
            log.warn("Rejected malformed {} header (length {}); assigned a new one", RequestIds.HEADER, incoming.length());
        }

        response.setHeader(RequestIds.HEADER, requestId);
        Tracer t = tracer.getIfAvailable();
        Span span = t == null ? null : t.currentSpan();
        if (span != null) {
            span.tag(RequestIds.SPAN_TAG, requestId);
            response.setHeader(RequestIds.TRACE_ID_HEADER, span.context().traceId());
        }

        MDC.put(RequestIds.MDC_KEY, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(RequestIds.MDC_KEY);
        }
    }
}
