package dev.tracemind.common.eventpipe;

import dev.tracemind.common.RequestIds;
import dev.tracemind.common.Traces;
import dev.tracemind.eventpipe.EventBuilder;
import dev.tracemind.eventpipe.EventPipeClient;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Reports server errors to eventpipe with the trace they happened in: {@code trace_id}/{@code request_id} tags, a
 * {@code trace} context and a Jaeger link on the event, and {@code eventpipe.event_id} on the span — so either side
 * leads to the other.
 */
public class EventPipeReporter implements AutoCloseable {

    public static final String SPAN_TAG = "eventpipe.event_id";

    private final EventPipeClient client;
    private final EventBuilder builder;
    private final String service;
    private final String environment;
    private final String release;
    private final String jaegerUrl;
    private final ObjectProvider<Tracer> tracer;

    public EventPipeReporter(EventPipeClient client, EventBuilder builder, String service, String environment,
            String release, String jaegerUrl, ObjectProvider<Tracer> tracer) {
        this.client = client;
        this.builder = builder;
        this.service = service;
        this.environment = environment;
        this.release = release;
        this.jaegerUrl = jaegerUrl.replaceAll("/+$", "");
        this.tracer = tracer;
    }

    /** Returns the queued event ID, or null on a dropped event or capture failure. */
    public String capture(Throwable error, HttpServletRequest request, boolean handled, String mechanism) {
        try {
            Map<String, Object> event = builder.exceptionEvent(error, "error", handled, mechanism);
            Map<String, String> tags = new LinkedHashMap<>();
            tags.put("service", service);
            String traceId = Traces.currentTraceId(tracer);
            Tracer t = tracer.getIfAvailable();
            Span span = t == null ? null : t.currentSpan();
            if (traceId != null) {
                tags.put("trace_id", traceId);
                @SuppressWarnings("unchecked")
                Map<String, Object> contexts = (Map<String, Object>) event.get("contexts");
                contexts.put("trace", Map.of("trace_id", traceId, "span_id", span.context().spanId()));
                event.put("extra", Map.of("jaeger_url", jaegerUrl + "/trace/" + traceId));
            }
            String requestId = MDC.get(RequestIds.MDC_KEY);
            if (requestId != null) {
                tags.put("request_id", requestId);
            }
            if (request != null) {
                Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                tags.put("http.route", route == null ? request.getRequestURI() : route.toString());
                // Path only: no query string, headers or body leave the service.
                event.put("request", Map.of("method", request.getMethod(), "url", request.getRequestURI()));
            }
            tags.replaceAll((k, v) -> v.length() > 256 ? v.substring(0, 256) : v);
            event.put("tags", tags);
            event.put("release", release);
            event.put("environment", environment);
            event.put("server_name", service);
            String id = client.capture(event);
            if (id != null && span != null) {
                span.tag(SPAN_TAG, id);
            }
            return id;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public EventPipeClient client() {
        return client;
    }

    @Override
    public void close() {
        client.close();
    }
}
